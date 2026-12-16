package com.rerag.service.cache;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class InMemoryKnowledgeEpochTest {

    @Test
    void startsAtZeroAndAdvancesMonotonically() {
        InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();

        assertThat(epoch.current()).isZero();
        assertThat(epoch.bump()).isEqualTo(1);
        assertThat(epoch.bump()).isEqualTo(2);
        assertThat(epoch.current()).isEqualTo(2);
    }
}
