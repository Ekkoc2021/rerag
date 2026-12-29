package com.rerag.boot.meeting;

import org.junit.jupiter.api.Test;
import static com.rerag.boot.meeting.MeetingTrials.Arm.*;
import static org.assertj.core.api.Assertions.assertThat;

class MeetingTrialsTest {
    @Test void routingUsesOnlyTheQuestion() {
        assertThat(MeetingTrials.route("哪个维护团队负责？")).isEqualTo(D);
        assertThat(MeetingTrials.route("分别配备什么设备？")).isEqualTo(GLOBAL);
        assertThat(MeetingTrials.route("报价是多少？")).isEqualTo(B);
    }

    @Test void independentFactorsAndSharedRetryBudget() {
        assertThat(A.graph || B.graph || A.concise || C.concise).isFalse();
        assertThat(C.graph && D.graph && B.concise && D.concise).isTrue();
        assertThat(A.retry || B.retry || C.retry || D.retry).isFalse();
        assertThat(RETRY.retry).isTrue();
    }
}
