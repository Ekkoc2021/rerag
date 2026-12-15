package com.rerag.service.reasoning;

import com.rerag.service.reasoning.model.AnswerResponse;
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
 * <p>The adapter does not check numeric tokens or require the answer body to carry citation
 * markers: those are deterministic rules enforced by {@link AnswerVerifier} after generation, so a
 * failure there is a verification refusal, not a contract violation.
 */
public final class LlmAnswerGenerator implements AnswerGenerator {

    private final ChatClient chatClient;
    private final BeanOutputConverter<AnswerResponse> converter =
            new BeanOutputConverter<>(AnswerResponse.class);

    public LlmAnswerGenerator(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
    }

    @Override
    public AnswerDraft generate(String question, List<EvidenceHit> evidence) {
        List<EvidenceHit> supplied = List.copyOf(evidence);
        Map<String, EvidenceHit> byNumber = EvidenceNumbering.number(supplied);
        AnswerResponse response = request(AnswerPrompts.user(question, byNumber));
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

    private AnswerResponse request(String userPrompt) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(AnswerPrompts.system()),
                            new UserMessage(userPrompt + "\n\n" + converter.getFormat()))))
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
            AnswerResponse response = converter.convert(content);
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
