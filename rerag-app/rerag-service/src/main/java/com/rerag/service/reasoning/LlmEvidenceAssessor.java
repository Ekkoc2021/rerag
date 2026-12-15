package com.rerag.service.reasoning;

import com.rerag.service.reasoning.model.AssessmentResponse;
import com.rerag.service.reasoning.prompt.AssessorPrompts;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
 * LLM-backed {@link EvidenceAssessor}. Each request deduplicates the evidence by
 * {@code chunkId@documentVersion}, orders it deterministically and exposes opaque references
 * {@code e1..eN} in the prompt. The model may cite only those references; the adapter maps them back
 * to the real {@link EvidenceHit}. This keeps chunk ids and metadata (which may contain delimiter
 * sequences or be very long) out of the citation contract. Unknown, duplicate or empty citations,
 * malformed JSON, unknown verdicts and a gap without concrete new criteria raise
 * {@link LlmResponseException}; the adapter never silently converts a broken model answer into
 * "not enough evidence". Deterministic applicability and conflict checks remain in the graph after
 * this adapter returns.
 *
 * <p>The gap criteria keep the sub-question's region, channel, applicability time, product and
 * limit, so an assessment cannot widen retrieval scope.
 */
public final class LlmEvidenceAssessor implements EvidenceAssessor {

    private final ChatClient chatClient;
    private final BeanOutputConverter<AssessmentResponse> converter =
            new BeanOutputConverter<>(AssessmentResponse.class);

    public LlmEvidenceAssessor(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
    }

    @Override
    public Assessment assess(SubQuestion subQuestion, List<EvidenceHit> evidence) {
        List<EvidenceHit> supplied = List.copyOf(evidence);
        Map<String, EvidenceHit> byNumber = numberEvidence(supplied);
        AssessmentResponse response = request(AssessorPrompts.user(subQuestion, byNumber));
        String verdict = requireText(response.verdict(), "verdict").toUpperCase(Locale.ROOT);
        return switch (verdict) {
            case "SUFFICIENT" -> sufficient(response.evidenceIds(), byNumber);
            case "GAP" -> gap(response.newCriteria(), subQuestion.criteria());
            case "UNANSWERABLE" -> new Assessment.Unanswerable(
                    requireText(response.reason(), "reason"));
            case "CONFLICT" -> conflict(response.evidenceIds(), byNumber);
            default -> throw new LlmResponseException(
                    "Evidence assessor returned unknown verdict: " + response.verdict());
        };
    }

    private AssessmentResponse request(String userPrompt) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(AssessorPrompts.system()),
                            new UserMessage(userPrompt + "\n\n" + converter.getFormat()))))
                    .call()
                    .content();
        } catch (RuntimeException e) {
            // The call itself failed before any content arrived: this is a transport/gateway
            // problem, not a contract violation, so the orchestration layer must not degrade it.
            throw new ModelInvocationException("Evidence assessor model call failed", e);
        }
        if (content == null || content.isBlank()) {
            throw new LlmResponseException("Evidence assessor returned no content");
        }
        try {
            AssessmentResponse response = converter.convert(content);
            if (response == null) {
                throw new LlmResponseException("Evidence assessor returned unconvertible content");
            }
            return response;
        } catch (LlmResponseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new LlmResponseException("Evidence assessor returned malformed JSON", e);
        }
    }

    /**
     * Deduplicates identical records, fails hard on conflicting metadata for one identity, then
     * assigns {@code e1..eN} in a stable order based on the internal {@code chunkId@version} key.
     */
    private static Map<String, EvidenceHit> numberEvidence(List<EvidenceHit> evidence) {
        Map<String, EvidenceHit> unique = new LinkedHashMap<>();
        for (EvidenceHit hit : evidence) {
            Objects.requireNonNull(hit, "evidence hit");
            String key = evidenceKey(hit);
            EvidenceHit previous = unique.putIfAbsent(key, hit);
            if (previous != null && !previous.equals(hit)) {
                // The retriever/index returned two different records for one identity. This is an
                // upstream data bug, not a model contract violation, so it must fail hard and must
                // not be degraded into REFLECTION_UNAVAILABLE.
                throw new IllegalArgumentException(
                        "Conflicting evidence metadata for the same evidence id: " + key);
            }
        }
        List<EvidenceHit> ordered = new ArrayList<>(unique.values());
        ordered.sort(Comparator.comparing(LlmEvidenceAssessor::evidenceKey));
        Map<String, EvidenceHit> byNumber = new LinkedHashMap<>();
        int number = 1;
        for (EvidenceHit hit : ordered) {
            byNumber.put("e" + number++, hit);
        }
        return byNumber;
    }

    /** Internal identity: the same chunk at a different version is a different piece of evidence. */
    static String evidenceKey(EvidenceHit hit) {
        return hit.chunkId() + "@" + hit.documentVersion();
    }

    private static Assessment sufficient(List<String> citedIds, Map<String, EvidenceHit> byNumber) {
        List<EvidenceHit> cited = resolveCitations(citedIds, byNumber);
        if (cited.isEmpty()) {
            throw new LlmResponseException("SUFFICIENT verdict cited no evidence");
        }
        return new Assessment.Sufficient(cited);
    }

    private static Assessment conflict(List<String> citedIds, Map<String, EvidenceHit> byNumber) {
        List<EvidenceHit> cited = resolveCitations(citedIds, byNumber);
        if (cited.isEmpty()) {
            throw new LlmResponseException("CONFLICT verdict cited no evidence");
        }
        return new Assessment.Conflict(cited);
    }

    private static Assessment gap(AssessmentResponse.NewCriteria newCriteria,
                                  EvidenceQuery.Request base) {
        if (newCriteria == null) {
            throw new LlmResponseException("GAP verdict requires newCriteria");
        }
        String searchQuestion = requireText(newCriteria.searchQuestion(),
                "newCriteria.searchQuestion");
        if (searchQuestion.equalsIgnoreCase(base.question().trim())) {
            throw new LlmResponseException(
                    "GAP verdict must propose a new search statement different from the previous round");
        }
        String productCode = base.productCode() != null
                ? base.productCode() : blankToNull(newCriteria.productCode());
        return new Assessment.Gap(new EvidenceQuery.Request(searchQuestion, productCode,
                base.region(), base.channel(), base.asOf(), base.limit()));
    }

    private static List<EvidenceHit> resolveCitations(List<String> citedIds,
                                                      Map<String, EvidenceHit> byNumber) {
        if (citedIds == null || citedIds.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<EvidenceHit> cited = new ArrayList<>(citedIds.size());
        for (String rawId : citedIds) {
            String id = requireText(rawId, "evidence id");
            if (!seen.add(id)) {
                throw new LlmResponseException("Evidence assessor cited duplicate evidence id: " + id);
            }
            EvidenceHit hit = byNumber.get(id);
            if (hit == null) {
                throw new LlmResponseException(
                        "Evidence assessor cited evidence id not present in input: " + id);
            }
            cited.add(hit);
        }
        return List.copyOf(cited);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new LlmResponseException("Evidence assessor returned a blank " + name);
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
