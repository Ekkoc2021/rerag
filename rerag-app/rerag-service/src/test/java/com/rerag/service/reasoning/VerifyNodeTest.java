package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Verification-node guards, success bookkeeping and failure detail. */
class VerifyNodeTest {

    private static final EvidenceHit HIT = ReasoningFixtures.hit("shop", "价格 30 GEL");

    @Test
    void generationUnavailableSkipsVerificationEntirely() {
        assertSkipped(Map.of(ReasoningStateKeys.GENERATION_UNAVAILABLE, true));
    }

    @Test
    void generationRefusedSkipsVerificationEntirely() {
        assertSkipped(Map.of(ReasoningStateKeys.GENERATION_REFUSED, true));
    }

    @Test
    void aVerifiedDraftBecomesTheAnswerAndClearsTheDraft() {
        Map<String, Object> update = new VerifyNode().apply(state("价格 30 GEL [e1]。"));

        assertThat(update)
                .containsEntry(ReasoningStateKeys.ANSWER, "价格 30 GEL [e1]。")
                .containsEntry(ReasoningStateKeys.ANSWER_DRAFT, "")
                .containsEntry(ReasoningStateKeys.CITATIONS, List.of(HIT));
        assertThat(update).doesNotContainKey(ReasoningStateKeys.VERIFICATION_FAILED);
    }

    @Test
    void aRejectedDraftKeepsTheViolationAndDoesNotBecomeTheAnswer() {
        Map<String, Object> update = new VerifyNode().apply(state("价格 99 GEL [e1]。"));

        assertThat(update).containsEntry(ReasoningStateKeys.VERIFICATION_FAILED, true);
        assertThat((String) update.get(ReasoningStateKeys.REFUSAL_DETAIL)).contains("99");
        assertThat(update).doesNotContainKeys(ReasoningStateKeys.ANSWER,
                ReasoningStateKeys.ANSWER_DRAFT);
    }

    @Test
    void outputCitationsContainOnlyTheEvidenceActuallyCitedByTheBody() {
        EvidenceHit second = ReasoningFixtures.hit("z-other", "价格 40 GEL");
        Map<String, Object> values = new HashMap<>();
        values.put(ReasoningStateKeys.ANSWER_DRAFT, "价格 30 GEL [e1]。");
        values.put(ReasoningStateKeys.CITATIONS, List.of(HIT, second));
        values.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of(HIT, second));

        Map<String, Object> update = new VerifyNode().apply(new OverAllState(values));

        assertThat(update.get(ReasoningStateKeys.CITATIONS)).isEqualTo(List.of(HIT));
        assertThat(update).containsEntry(ReasoningStateKeys.ANSWER, "价格 30 GEL [e1]。");
    }

    private static void assertSkipped(Map<String, Object> extra) {
        Map<String, Object> values = values("价格 30 GEL [e9]。");
        values.putAll(extra);

        Map<String, Object> update = new VerifyNode().apply(new OverAllState(values));

        assertThat(update).isEmpty();
    }

    private static OverAllState state(String draft) {
        return new OverAllState(values(draft));
    }

    private static Map<String, Object> values(String draft) {
        Map<String, Object> values = new HashMap<>();
        values.put(ReasoningStateKeys.ANSWER_DRAFT, draft);
        values.put(ReasoningStateKeys.CITATIONS, List.of(HIT));
        values.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of(HIT));
        return values;
    }
}
