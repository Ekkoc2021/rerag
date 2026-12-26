package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Calls the answer generator with the caller question and exactly the eligible evidence that
 * passed reflection. A contract violation is degraded into {@link RefusalReason#GENERATION_UNAVAILABLE}
 * and never falls back to an unverified answer: the draft and citations are not stored on that
 * path. An explicit refusal marker is recorded with the model's reason so finalisation refuses as
 * {@link RefusalReason#GENERATION_REFUSED} without degrading. Drafts longer than
 * {@link AnswerGenerator#MAX_ANSWER_LENGTH} code points are rejected as a contract violation. A
 * model invocation failure is not caught and propagates.
 */
final class GenerateNode implements NodeAction {

    private final AnswerGenerator generator;

    GenerateNode(AnswerGenerator generator) {
        this.generator = Objects.requireNonNull(generator, "generator");
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String question = state.value(ReasoningStateKeys.QUESTION, "");
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        AnswerDraft draft;
        try {
            var scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class);
            draft = scope.isPresent() ? generator.generate(question, List.copyOf(eligible), scope.get())
                    : generator.generate(question, List.copyOf(eligible));
            validateDraft(draft);
        } catch (LlmResponseException e) {
            return Map.of(
                    ReasoningStateKeys.GENERATION_UNAVAILABLE, true,
                    ReasoningStateKeys.DEGRADED, true,
                    ReasoningStateKeys.DEGRADATION_REASON,
                    DegradationReason.GENERATION_CONTRACT_VIOLATION.name());
        }
        if (draft instanceof AnswerDraft.Refused refused) {
            return Map.of(
                    ReasoningStateKeys.GENERATION_REFUSED, true,
                    ReasoningStateKeys.REFUSAL_DETAIL, refused.reason().trim());
        }
        AnswerDraft.Answered answered = (AnswerDraft.Answered) draft;
        return Map.of(
                ReasoningStateKeys.ANSWER_DRAFT, answered.text().trim(),
                ReasoningStateKeys.CITATIONS, answered.citedEvidence());
    }

    private static void validateDraft(AnswerDraft draft) {
        if (draft == null) {
            throw new LlmResponseException("Answer generator returned null");
        }
        if (draft instanceof AnswerDraft.Answered answered) {
            validateAnswered(answered);
        }
        if (draft instanceof AnswerDraft.Refused refused && refused.reason().isBlank()) {
            throw new LlmResponseException("Answer generator returned a blank refusal reason");
        }
    }

    private static void validateAnswered(AnswerDraft.Answered answered) {
        if (answered.text().isBlank() || answered.citedEvidence().isEmpty()) {
            throw new LlmResponseException(
                    "Answer generator returned an empty answer or no citations");
        }
        if (answered.text().codePointCount(0, answered.text().length())
                > AnswerGenerator.MAX_ANSWER_LENGTH) {
            throw new LlmResponseException("Answer generator returned an overlong answer");
        }
    }
}
