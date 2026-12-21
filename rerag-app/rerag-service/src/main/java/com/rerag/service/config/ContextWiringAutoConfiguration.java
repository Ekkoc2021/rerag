package com.rerag.service.config;

import com.rerag.service.context.CharBasedTokenEstimator;
import com.rerag.service.context.ContextAssembler;
import com.rerag.service.context.ContextCompressor;
import com.rerag.service.context.ContextManager;
import com.rerag.service.context.ContextMetrics;
import com.rerag.service.context.ContextProperties;
import com.rerag.service.context.ContextProvider;
import com.rerag.service.context.ContextRenderer;
import com.rerag.service.context.ContextRetriever;
import com.rerag.service.context.DbConversationRetriever;
import com.rerag.service.context.ExternalContextHttpClient;
import com.rerag.service.context.ExternalContextProvider;
import com.rerag.service.context.HybridContextProvider;
import com.rerag.service.context.LlmQueryRewriter;
import com.rerag.service.context.LlmSummaryCompressor;
import com.rerag.service.context.LocalContextProvider;
import com.rerag.service.context.PassthroughQueryRewriter;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.RemoteContextCompressor;
import com.rerag.service.context.SlidingWindowCompressor;
import com.rerag.service.context.ThirdPartyMemoryRetriever;
import com.rerag.service.context.TokenEstimator;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.InMemoryConversationStore;
import com.rerag.service.reasoning.ChatClientConfig;
import com.rerag.service.reasoning.LlmReasoningConfig;
import java.time.Clock;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Wires conversation context defaults. Every bean backs off when the application supplies its own
 * implementation, so providers, sources, compressors, retrievers and rewriters can be replaced
 * without touching the answer path.
 *
 * <p>{@code rerag.context.mode=local} (the default) keeps the original local beans. Modes
 * {@code external} and {@code hybrid} additionally wire {@link ExternalContextHttpClient} (when
 * {@code rerag.context.external.base-url} is present), the matching {@link ContextProvider} and
 * {@link ThirdPartyMemoryRetriever} (unless {@code rerag.context.retriever=local}).
 * {@code rerag.context.compressor=local|remote|auto} selects local summary/sliding-window
 * compression or {@link RemoteContextCompressor}. Construction validates configuration only;
 * no network call happens at startup. A non-local mode (or remote compressor/retriever selection)
 * without a base URL fails startup with an explicit message. In JDBC persistence mode
 * {@link JdbcPersistenceConfig} registers the MyBatis-Plus conversation store; in reference mode
 * this configuration registers {@link InMemoryConversationStore}.
 */
@AutoConfiguration(after = {ChatClientConfig.class, LlmReasoningConfig.class,
        JdbcPersistenceConfig.class, LocalReasoningConfig.class,
        IngestionWiringAutoConfiguration.class})
@EnableConfigurationProperties(ContextProperties.class)
public class ContextWiringAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(TokenEstimator.class)
    public TokenEstimator tokenEstimator() {
        return new CharBasedTokenEstimator();
    }

    @Bean
    @ConditionalOnMissingBean(ContextAssembler.class)
    public ContextAssembler contextAssembler(TokenEstimator tokenEstimator,
                                             ContextProperties properties) {
        return new ContextAssembler(tokenEstimator, properties);
    }

    @Bean
    @ConditionalOnMissingBean(ContextRenderer.class)
    public ContextRenderer contextRenderer() {
        return new ContextRenderer();
    }

    @Bean
    @ConditionalOnMissingBean(ConversationStore.class)
    @Conditional(NotJdbcPersistenceCondition.class)
    public ConversationStore inMemoryConversationStore() {
        return new InMemoryConversationStore();
    }

    @Bean
    @ConditionalOnMissingBean(ExternalContextHttpClient.class)
    @Conditional(ExternalBaseUrlConfiguredCondition.class)
    public ExternalContextHttpClient externalContextHttpClient(ContextProperties properties) {
        return new ExternalContextHttpClient(properties.external());
    }

    @Bean
    @ConditionalOnMissingBean(ContextRetriever.class)
    public ContextRetriever contextRetriever(ConversationStore conversationStore,
                                             TokenEstimator tokenEstimator,
                                             ContextProperties properties,
                                             ObjectProvider<ExternalContextHttpClient> clients,
                                             ObjectProvider<ContextMetrics> metrics,
                                             ObjectProvider<Clock> clock) {
        if (useThirdPartyRetriever(properties)) {
            ExternalContextHttpClient client = clients.getIfAvailable();
            if (client == null) {
                String reason = ContextProperties.RETRIEVER_THIRD_PARTY.equals(
                        properties.retriever())
                        ? "rerag.context.retriever is third-party"
                        : "rerag.context.mode is " + properties.mode();
                throw new IllegalStateException(
                        "rerag.context.external.base-url must be configured when " + reason);
            }
            return new ThirdPartyMemoryRetriever(client, tokenEstimator,
                    metrics.getIfAvailable(ContextMetrics::noop),
                    clock.getIfAvailable(Clock::systemUTC));
        }
        return new DbConversationRetriever(conversationStore, tokenEstimator);
    }

    private static boolean useThirdPartyRetriever(ContextProperties properties) {
        if (ContextProperties.RETRIEVER_THIRD_PARTY.equals(properties.retriever())) {
            return true;
        }
        return ContextProperties.RETRIEVER_AUTO.equals(properties.retriever())
                && !ContextProperties.MODE_LOCAL.equals(properties.mode());
    }

    @Bean
    @ConditionalOnMissingBean(ContextCompressor.class)
    public ContextCompressor contextCompressor(ObjectProvider<ChatClient> chatClient,
                                               TokenEstimator tokenEstimator,
                                               ObjectProvider<Clock> clock,
                                               ContextProperties properties,
                                               ObjectProvider<ExternalContextHttpClient> clients,
                                               ObjectProvider<ConversationStore> stores,
                                               ObjectProvider<ContextMetrics> metrics,
                                               @Value("${spring.ai.openai.chat.options.model:default}")
                                               String modelVersion) {
        boolean remoteRequested =
                ContextProperties.COMPRESSOR_REMOTE.equals(properties.compressor());
        boolean autoRemote = ContextProperties.COMPRESSOR_AUTO.equals(properties.compressor())
                && clients.getIfAvailable() != null;
        if (remoteRequested || autoRemote) {
            ExternalContextHttpClient client = clients.getIfAvailable();
            if (client == null) {
                throw new IllegalStateException(
                        "rerag.context.external.base-url must be configured when"
                                + " rerag.context.compressor is " + properties.compressor());
            }
            return new RemoteContextCompressor(client, tokenEstimator,
                    stores.getIfAvailable(), metrics.getIfAvailable(ContextMetrics::noop));
        }
        ChatClient effectiveClient = chatClient.getIfAvailable();
        if (effectiveClient != null) {
            return new LlmSummaryCompressor(effectiveClient, tokenEstimator,
                    clock.getIfAvailable(Clock::systemUTC), modelVersion);
        }
        return new SlidingWindowCompressor(tokenEstimator);
    }

    @Bean
    @ConditionalOnMissingBean(QueryRewriter.class)
    @ConditionalOnProperty(prefix = "rerag.context", name = "rewrite-enabled",
            havingValue = "true", matchIfMissing = true)
    public QueryRewriter llmQueryRewriter(ObjectProvider<ChatClient> chatClient,
                                          ContextRenderer renderer) {
        ChatClient client = chatClient.getIfAvailable();
        return client == null ? new PassthroughQueryRewriter()
                : new LlmQueryRewriter(client, renderer);
    }

    @Bean
    @ConditionalOnMissingBean(QueryRewriter.class)
    public QueryRewriter passthroughQueryRewriter() {
        return new PassthroughQueryRewriter();
    }

    @Bean
    @ConditionalOnMissingBean(ContextManager.class)
    public ContextManager contextManager(ConversationStore conversationStore,
                                         ObjectProvider<ContextRetriever> retriever,
                                         ObjectProvider<ContextCompressor> compressor,
                                         ContextAssembler assembler, TokenEstimator tokenEstimator,
                                         ContextProperties properties) {
        return new ContextManager(conversationStore, retriever.getIfAvailable(),
                compressor.getIfAvailable(), assembler, tokenEstimator, properties);
    }

    @Bean
    @ConditionalOnMissingBean(ContextProvider.class)
    public ContextProvider contextProvider(ConversationStore conversationStore,
                                           ContextManager contextManager,
                                           ContextAssembler assembler,
                                           TokenEstimator tokenEstimator,
                                           ContextProperties properties,
                                           ObjectProvider<ExternalContextHttpClient> clients,
                                           ObjectProvider<ContextMetrics> metrics,
                                           ObjectProvider<Clock> clock) {
        LocalContextProvider localContextProvider =
                new LocalContextProvider(conversationStore, contextManager);
        String mode = properties.mode();
        if (ContextProperties.MODE_LOCAL.equals(mode)) {
            return localContextProvider;
        }
        ExternalContextHttpClient client = clients.getIfAvailable();
        if (client == null) {
            throw new IllegalStateException("rerag.context.external.base-url must be configured"
                    + " when rerag.context.mode is " + mode);
        }
        ExternalContextProvider external = new ExternalContextProvider(localContextProvider,
                client, assembler, tokenEstimator,
                metrics.getIfAvailable(ContextMetrics::noop),
                clock.getIfAvailable(Clock::systemUTC));
        if (ContextProperties.MODE_EXTERNAL.equals(mode)) {
            return external;
        }
        return new HybridContextProvider(localContextProvider, external, assembler,
                metrics.getIfAvailable(ContextMetrics::noop));
    }

    /** Matches only when {@code rerag.context.external.base-url} binds to a non-blank value. */
    static final class ExternalBaseUrlConfiguredCondition implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String value = Binder.get(context.getEnvironment())
                    .bind("rerag.context.external.base-url", String.class).orElse("");
            return !value.isBlank();
        }
    }
}
