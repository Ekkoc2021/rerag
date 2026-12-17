package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import rerag.autoconfigure.HybridRetrievalAutoConfiguration;

class HybridRetrievalAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(HybridRetrievalAutoConfiguration.class))
            .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                    "rerag.elasticsearch.hybrid-enabled=true");

    @Test
    void registersProviderWhenModelBeanExistsInHybridElasticsearchMode() {
        runner.withBean(EmbeddingModel.class, () -> Mockito.mock(EmbeddingModel.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmbeddingProvider.class);
                    assertThat(context.getBean(EmbeddingProvider.class))
                            .isInstanceOf(SpringAiEmbeddingProvider.class);
                });
    }

    @Test
    void backsOffWithoutModelDifferentModeOrHybridDisabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
        });
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HybridRetrievalAutoConfiguration.class))
                .withPropertyValues("rerag.retrieval.mode=memory",
                        "rerag.elasticsearch.hybrid-enabled=true")
                .withBean(EmbeddingModel.class, () -> Mockito.mock(EmbeddingModel.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
                });
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HybridRetrievalAutoConfiguration.class))
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.elasticsearch.hybrid-enabled=false")
                .withBean(EmbeddingModel.class, () -> Mockito.mock(EmbeddingModel.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
                });
    }
}
