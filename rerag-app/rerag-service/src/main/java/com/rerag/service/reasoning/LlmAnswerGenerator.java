package com.rerag.service.reasoning;

import com.rerag.service.reasoning.model.AnswerResponse;
import com.rerag.service.reasoning.model.CourseResponse;
import com.rerag.service.reasoning.prompt.AnswerPrompts;
import com.rerag.service.retrieval.EvidenceHit;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * LLM-backed {@link AnswerGenerator}. The adapter exposes eligible evidence as opaque references
 * {@code e1..eN} in a stable {@code chunkId@version} order, so chunk ids and metadata never become
 * part of the citation contract. Declared citation references are NFKC-normalized,
 * bracket-stripped and case-folded, so {@code e1}, {@code E1}, {@code [E1]} and full-width forms
 * resolve to the same evidence. Malformed JSON, a blank answer, an empty/duplicate/unknown
 * citation list or a refusal marker without a reason raises {@link LlmResponseException}; the
 * orchestration layer degrades that into {@link RefusalReason#GENERATION_UNAVAILABLE} and never
 * exposes an unverified answer. A transport/gateway failure raises
 * {@link ModelInvocationException} and propagates.
 *
 * <p>In the course space only, claims are assembled server-side and one failed verification
 * can trigger a second attempt. The graph independently verifies the final draft in all modes.
 */
public final class LlmAnswerGenerator implements AnswerGenerator {

    private final ChatClient chatClient;
    private final BeanOutputConverter<AnswerResponse> converter =
            new BeanOutputConverter<>(AnswerResponse.class);
    private final BeanOutputConverter<CourseResponse> courseConverter =
            new BeanOutputConverter<>(CourseResponse.class);

    public LlmAnswerGenerator(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
    }

    @Override
    public AnswerDraft generate(String question, List<EvidenceHit> evidence) {
        return draft(question, evidence, null);
    }

    @Override
    public AnswerDraft generate(String question, List<EvidenceHit> evidence, RequestScope scope) {
        return draft(question, evidence, Objects.requireNonNull(scope, "scope"));
    }

    private AnswerDraft draft(String question, List<EvidenceHit> evidence, RequestScope scope) {
        boolean course = scope != null && scope.courseOnly();
        List<EvidenceHit> supplied = List.copyOf(evidence);
        Map<String, EvidenceHit> byNumber = EvidenceNumbering.number(supplied);
        String user = AnswerPrompts.user(question, byNumber, course);
        if (!course) {
            String system = scope == null ? AnswerPrompts.system() : AnswerPrompts.atTime(scope.asOf());
            return decode(request(user, system, converter), byNumber);
        }
        String system = AnswerPrompts.course();
        AnswerDraft first = assemble(request(user, system, courseConverter), byNumber);
        if (first instanceof AnswerDraft.Answered answer
                && answer.text().codePointCount(0, answer.text().length()) <= MAX_ANSWER_LENGTH) {
            var verification = AnswerVerifier.verify(answer.text(), answer.citedEvidence(), supplied, true);
            if (verification.verified()) return first;
            // Reuse the same evidence. Never send the rejected draft or internal error to the model.
            String hint = AnswerPrompts.retryHint(verification.violation().orElseThrow());
            return assemble(request(user, system + hint, courseConverter), byNumber);
        }
        return first;
    }

    private static AnswerDraft assemble(CourseResponse response, Map<String, EvidenceHit> byNumber) {
        if (Boolean.TRUE.equals(response.refused())) {
            return new AnswerDraft.Refused(requireText(response.reason(), "reason"));
        }
        if (!Boolean.FALSE.equals(response.refused()) || response.claims() == null
                || response.claims().isEmpty() || response.claims().size() > 32) {
            throw new LlmResponseException("Invalid course claims");
        }
        StringBuilder text = new StringBuilder();
        Set<EvidenceHit> cited = new LinkedHashSet<>();
        for (var claim : response.claims()) {
            if (claim == null) throw new LlmResponseException("Missing claim");
            String fact = requireText(claim.text(), "text").replaceFirst("[。.!！?？；;]+$", "").strip();
            String normalized = Normalizer.normalize(fact, Normalizer.Form.NFKC);
            if (normalized.codePoints().noneMatch(Character::isLetterOrDigit)
                    || normalized.matches("(?is).*\\[e\\d+\\].*")
                    || normalized.matches("(?s).*[。;!?\\r\\n].*")) {
                throw new LlmResponseException("Expected one unmarked statement per claim");
            }
            var sources = resolveCitations(claim.evidenceIds(), byNumber);
            if (sources.isEmpty()) throw new LlmResponseException("Claim without evidence");
            text.append(fact);
            for (String id : claim.evidenceIds()) {
                text.append('[').append(normalizeEvidenceReference(id)).append(']');
            }
            cited.addAll(sources);
            text.append('。');
        }
        return new AnswerDraft.Answered(text.toString(), List.copyOf(cited));
    }

    private AnswerDraft decode(AnswerResponse response, Map<String, EvidenceHit> byNumber) {
        if (Boolean.TRUE.equals(response.refused())) {
            return new AnswerDraft.Refused(requireText(response.reason(), "reason"));
        }
        String text = requireText(response.answer(), "answer");
        List<EvidenceHit> cited = resolveCitations(response.evidenceIds(), byNumber);
        if (cited.isEmpty()) {
            throw new LlmResponseException("Answer generator cited no evidence");
        }
        return new AnswerDraft.Answered(text, cited);
    }

    private <T> T request(String userPrompt, String system, BeanOutputConverter<T> schema) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(system),
                            new UserMessage(userPrompt + "\n\n" + schema.getFormat()))))
                    .call()
                    .content();
        } catch (RuntimeException e) {
            // The call itself failed before any content arrived: this is a transport/gateway
            // problem, not a contract violation, so the orchestration layer must not degrade it.
            throw new ModelInvocationException("Answer generator model call failed", e);
        }
        if (content == null || content.isBlank()) {
            throw new LlmResponseException("Answer generator returned no content");
        }
        try {
            T response = schema.convert(content);
            if (response == null) {
                throw new LlmResponseException("Answer generator returned unconvertible content");
            }
            return response;
        } catch (LlmResponseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new LlmResponseException("Answer generator returned malformed JSON", e);
        }
    }

    private static List<EvidenceHit> resolveCitations(List<String> citedIds,
                                                      Map<String, EvidenceHit> byNumber) {
        if (citedIds == null || citedIds.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<EvidenceHit> cited = new ArrayList<>(citedIds.size());
        for (String rawId : citedIds) {
            String id = normalizeEvidenceReference(rawId);
            if (!seen.add(id)) {
                throw new LlmResponseException("Answer generator cited duplicate evidence id: " + id);
            }
            EvidenceHit hit = byNumber.get(id);
            if (hit == null) {
                throw new LlmResponseException(
                        "Answer generator cited evidence id not present in input: " + id);
            }
            cited.add(hit);
        }
        return List.copyOf(cited);
    }

    /**
     * Accepts the same reference spellings the answer body may use: NFKC (so full-width letters
     * become ASCII), optional surrounding brackets, and case-insensitive {@code e1}/{@code E1}.
     */
    private static String normalizeEvidenceReference(String rawId) {
        String value = requireText(rawId, "evidence id");
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).trim();
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        if (normalized.isEmpty()) {
            throw new LlmResponseException("Answer generator returned a blank evidence id");
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new LlmResponseException("Answer generator returned a blank " + name);
        }
        return value.trim();
    }
}
