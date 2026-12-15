package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Finalisation re-applies the eligibility gate and exposes refusal details. */
class FinalizeNodeTest {

    private static final String ANSWER = "营业厅价格 30 GEL [e1]。";

    @Test
    void aVerifiedAnswerIsExposedOnlyWhenTheEligibilityGateStillPasses() {
        EvidenceHit hit = ReasoningFixtures.hit("shop", "价格 30 GEL");

        ReasoningResult result = finalize(state(hit, List.of(hit), List.of(hit)));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.answer()).isEqualTo(ANSWER);
        assertThat(result.citations()).containsExactly(hit);
    }

    @Test
    void anInapplicableAnswerIsRejectedEvenWhenTheDraftWasVerified() {
        EvidenceHit web = ReasoningFixtures.tariff("web", ReasoningFixtures.WEB,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL").hit();

        ReasoningResult result = finalize(state(web, List.of(web), List.of(web)));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void aConflictInCurrentEvidenceOverridesAnOtherwiseVerifiedAnswer() {
        EvidenceHit first = ReasoningFixtures.tariff("shop-a", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL").hit();
        EvidenceHit second = ReasoningFixtures.tariff("shop-b", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "40 GEL").hit();

        Map<String, Object> values = state(first, List.of(first), List.of(first));
        values.put(ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION,
                Map.of("sq-1", List.of(first, second)));

        ReasoningResult result = finalize(values);

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.CONFLICT);
    }

    @Test
    void aGenerationRefusalKeepsItsDetailWithoutDegrading() {
        EvidenceHit hit = ReasoningFixtures.hit("shop", "价格 30 GEL");
        Map<String, Object> values = state(hit, List.of(hit), List.of(hit));
        values.put(ReasoningStateKeys.GENERATION_REFUSED, true);
        values.put(ReasoningStateKeys.REFUSAL_DETAIL, "证据不足以回答");

        ReasoningResult result = finalize(values);

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_REFUSED);
        assertThat(result.refusalDetail()).isEqualTo("证据不足以回答");
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void aVerificationFailureKeepsItsDetailAndRejectedDraft() {
        EvidenceHit hit = ReasoningFixtures.hit("shop", "价格 30 GEL");
        Map<String, Object> values = state(hit, List.of(hit), List.of(hit));
        values.put(ReasoningStateKeys.VERIFICATION_FAILED, true);
        values.put(ReasoningStateKeys.REFUSAL_DETAIL, "number 99 is not grounded");
        values.put(ReasoningStateKeys.ANSWER_DRAFT, "价格 99 GEL [e1]。");

        ReasoningResult result = finalize(values);

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.refusalDetail()).isEqualTo("number 99 is not grounded");
        assertThat(result.answerDraft()).isEqualTo("价格 99 GEL [e1]。");
        assertThat(result.citations()).isEmpty();
    }

    private static ReasoningResult finalize(Map<String, Object> values) {
        Map<String, Object> update = new FinalizeNode().apply(new OverAllState(values));
        return (ReasoningResult) update.get(ReasoningStateKeys.RESULT);
    }

    private static Map<String, Object> state(EvidenceHit assessed, List<EvidenceHit> eligible,
                                             List<EvidenceHit> currentEvidence) {
        Map<String, Object> values = new HashMap<>();
        values.put(ReasoningStateKeys.SCOPE, ReasoningFixtures.shopScope(ReasoningFixtures.RETAIL));
        values.put(ReasoningStateKeys.SUB_QUESTIONS, List.of(ReasoningFixtures.subQuestion(
                "sq-1", "营业厅价格", ReasoningFixtures.criteria("价格?", ReasoningFixtures.SHOP))));
        values.put(ReasoningStateKeys.ASSESSMENTS,
                List.of(new Assessment.Sufficient(List.of(assessed))));
        values.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, eligible);
        values.put(ReasoningStateKeys.CITATIONS, eligible);
        values.put(ReasoningStateKeys.ANSWER, ANSWER);
        values.put(ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION,
                Map.of("sq-1", currentEvidence));
        values.put(ReasoningStateKeys.ROUND, 1);
        return values;
    }
}
