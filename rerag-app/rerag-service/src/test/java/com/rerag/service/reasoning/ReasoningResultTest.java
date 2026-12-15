package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReasoningResultTest {

    @Test
    void reflectionUnavailableRequiresADegradedResult() {
        assertThatThrownBy(() -> new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.REFLECTION_UNAVAILABLE, 1, List.of(), List.of(), List.of(),
                false, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("degraded");
    }

    @Test
    void reflectionUnavailableWithDegradedAndReasonIsAccepted() {
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.REFLECTION_UNAVAILABLE, 1, List.of(), List.of(), List.of(),
                true, DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
    }
}
