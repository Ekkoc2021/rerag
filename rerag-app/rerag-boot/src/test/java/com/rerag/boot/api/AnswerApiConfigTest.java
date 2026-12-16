package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.reasoning.ReasoningGraph;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** A cache without its epoch (or the reverse) is a misconfiguration, not a silent no-op. */
class AnswerApiConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AnswerApiConfig.class, MinimalReasoningConfig.class);

    @Test
    void failsWhenOnlyTheCacheIsProvided() {
        runner.withBean(AnswerCache.class, () -> mock(AnswerCache.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("must be provided together");
                });
    }

    @Test
    void failsWhenOnlyTheEpochIsProvided() {
        runner.withBean(KnowledgeEpoch.class, InMemoryKnowledgeEpoch::new)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("must be provided together");
                });
    }

    @Test
    void acceptsBothCacheAndEpoch() {
        runner.withBean(AnswerCache.class, () -> mock(AnswerCache.class))
                .withBean(KnowledgeEpoch.class, InMemoryKnowledgeEpoch::new)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void acceptsNeitherAndRunsWithoutCaching() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @Configuration(proxyBeanMethods = false)
    static class MinimalReasoningConfig {

        @Bean
        ReasoningGraph reasoningGraph() {
            return mock(ReasoningGraph.class);
        }
    }
}
