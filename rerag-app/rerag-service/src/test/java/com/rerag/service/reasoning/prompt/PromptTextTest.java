package com.rerag.service.reasoning.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PromptTextTest {

    @Test
    void longRunsOfAngleBracketsNeverLeaveATripleDelimiter() {
        assertThat(PromptText.data(">>>>>", 128)).doesNotContain(">>>");
        assertThat(PromptText.data("<<<<<", 128)).doesNotContain("<<<");
        assertThat(PromptText.data("A >>>>> B <<<<< C", 128))
                .doesNotContain(">>>", "<<<");
    }

    @Test
    void singleAndDoubleAngleBracketsAreNotChanged() {
        assertThat(PromptText.data("a < b > c << >> d", 128)).isEqualTo("a < b > c << >> d");
    }
}
