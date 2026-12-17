package rerag.autoconfigure;

import com.rerag.service.retrieval.EmbeddingProvider;
import com.rerag.service.retrieval.SpringAiEmbeddingProvider;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Exposes {@link SpringAiEmbeddingProvider} in hybrid mode when an {@link EmbeddingModel} bean
 * exists. This lives as an auto-configuration ordered after Spring AI's embedding auto-config so
 * {@code @ConditionalOnBean(EmbeddingModel.class)} sees a model configured from
 * {@code spring.ai.openai.api-key}; component-scanned user configuration is evaluated before
 * auto-configuration beans are registered.
 */
@AutoConfiguration(afterName =
        "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration")
@ConditionalOnProperty(prefix = "rerag.elasticsearch", name = "hybrid-enabled",
        havingValue = "true")
public class HybridRetrievalAutoConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "rerag.retrieval", name = "mode", havingValue = "elasticsearch")
    @ConditionalOnBean(EmbeddingModel.class)
    @ConditionalOnMissingBean(EmbeddingProvider.class)
    public EmbeddingProvider springAiEmbeddingProvider(EmbeddingModel embeddingModel) {
        return new SpringAiEmbeddingProvider(embeddingModel);
    }
}
