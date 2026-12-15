package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReasoningResultTest {

    private static final EvidenceHit TARIFF = ReasoningFixtures.hit("shop-tariff", "30 GEL");

    @Test
    void reflectionUnavailableRequiresADegradedResult() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.REFLECTION_UNAVAILABLE, null, 1, List.of(), List.of(), List.of(),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("degraded");
    }

    @Test
    void reflectionUnavailableWithDegradedAndReasonIsAccepted() {
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.REFLECTION_UNAVAILABLE, null, 1, List.of(), List.of(), List.of(),
                null, null, true, DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
    }

    @Test
    void answerReadyRequiresANonEmptyAnswerAndCitations() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(), List.of(TARIFF), " ", null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("answer");
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(), List.of(), "30 GEL [e1]", null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
    }

    @Test
    void answerReadyCannotCarryARefusalReasonDetailOrAnAnswerDraft() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY,
                RefusalReason.NO_EVIDENCE, null, 1, List.of(), List.of(), List.of(TARIFF),
                "30 GEL [e1]", null, false, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null,
                "detail", 1, List.of(), List.of(), List.of(TARIFF),
                "30 GEL [e1]", null, false, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(), List.of(TARIFF), "30 GEL [e1]", "draft", false, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusedResultsCannotCarryAnAnswerOrCitations() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.NO_EVIDENCE, null, 1, List.of(), List.of(), List.of(TARIFF),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.NO_EVIDENCE, null, 1, List.of(), List.of(), List.of(),
                "unverified answer", null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("answer");
    }

    @Test
    void verificationFailureKeepsTheDraftAndTheViolationDetailOnlyForAudit() {
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.VERIFICATION_FAILED, "number 99 does not appear in the cited evidence",
                1, List.of(), List.of(), List.of(), null,
                "营业厅价格为 99 GEL [e1]", false, null);

        assertThat(result.answer()).isNull();
        assertThat(result.answerDraft()).isEqualTo("营业厅价格为 99 GEL [e1]");
        assertThat(result.refusalDetail()).contains("99");
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void verificationFailureWithoutADraftOrDetailIsRejected() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.VERIFICATION_FAILED, "detail", 1, List.of(), List.of(), List.of(),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("draft");
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.VERIFICATION_FAILED, " ", 1, List.of(), List.of(), List.of(),
                null, "draft", false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detail");
    }

    @Test
    void generationUnavailableRequiresADegradedResult() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.GENERATION_UNAVAILABLE, null, 1, List.of(), List.of(), List.of(),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("degraded");
    }

    @Test
    void generationRefusedCarriesTheModelReasonWithoutBecomingDegraded() {
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.GENERATION_REFUSED, "证据不足以回答该问题", 1, List.of(), List.of(),
                List.of(), null, null, false, null);

        assertThat(result.refusalDetail()).isEqualTo("证据不足以回答该问题");
        assertThat(result.degraded()).isFalse();
        assertThat(result.answer()).isNull();
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void generationRefusedWithoutADetailIsRejected() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.GENERATION_REFUSED, " ", 1, List.of(), List.of(), List.of(),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detail");
    }

    @Test
    void aDegradedResultRequiresADegradationReason() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(), List.of(TARIFF), "30 GEL [e1]", null, true, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("degradation reason");
    }

    @Test
    void aNonDegradedResultCannotCarryADegradationReason() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(), List.of(TARIFF), "30 GEL [e1]", null, false,
                DegradationReason.PLANNER_CONTRACT_VIOLATION.name()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry");
    }

    @Test
    void otherRefusalsCannotCarryARefusalDetail() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.NO_EVIDENCE, "detail", 1, List.of(), List.of(), List.of(),
                null, null, false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detail");
    }
}
