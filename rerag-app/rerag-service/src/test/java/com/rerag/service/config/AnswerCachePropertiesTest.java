package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AnswerCachePropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void defaultsToOneHourAndTheDefaultPipelineVersion() {
        runner.run(context -> {
            AnswerCacheProperties properties = context.getBean(AnswerCacheProperties.class);

            assertThat(properties.ttl()).isEqualTo(Duration.ofHours(1));
            assertThat(properties.pipelineVersion())
                    .isEqualTo(AnswerCacheProperties.DEFAULT_PIPELINE_VERSION);
        });
    }

    @Test
    void bindsTtlAndPipelineVersionFromProperties() {
        runner.withPropertyValues(
                        "rerag.answer-cache.ttl=30s",
                        "rerag.answer-cache.pipeline-version=pipeline-v2")
                .run(context -> {
                    AnswerCacheProperties properties = context.getBean(AnswerCacheProperties.class);

                    assertThat(properties.ttl()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(properties.pipelineVersion()).isEqualTo("pipeline-v2");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AnswerCacheProperties.class)
    static class PropertiesConfig {
    }
}
