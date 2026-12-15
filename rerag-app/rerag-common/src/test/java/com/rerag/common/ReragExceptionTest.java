package com.rerag.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReragExceptionTest {
    @Test
    void keepsCodeAndMessage() {
        ReragException exception = new ReragException("RAG-0001", "知识空间不存在");

        assertThat(exception.getCode()).isEqualTo("RAG-0001");
        assertThat(exception).hasMessage("知识空间不存在");
    }
}
