package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.context.CharBasedTokenEstimator;
import com.rerag.service.context.ContextManager;
import com.rerag.service.context.ContextMetrics;
import com.rerag.service.context.ContextProperties;
import com.rerag.service.context.ContextProvider;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.TokenEstimator;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.reasoning.ReasoningGraph;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the answer API and its development identity resolver. The resolver is fail-closed and is
 * intended for local use only; a production deployment replaces {@link UserGrantResolver} with an
 * identity-provider-backed implementation through {@link ConditionalOnMissingBean}.
 *
 * <p>The answer cache is optional: the development memory stack supplies it, while a deployment
 * without a cache implementation simply runs every request through the graph. A production Redis
 * adapter can be supplied through the same {@link AnswerCache} port later.
 *
 * <p>{@link AnswerCache} and {@link KnowledgeEpoch} must be supplied together. Accepting only one
 * would silently disable invalidation (cache without epoch) or caching (epoch without cache), so
 * startup fails with an explicit message instead.
 *
 * <p>{@link TraceStore} and {@link MeterRegistry} are optional. Without a trace store the answer
 * path still returns trace ids but retains nothing; without a registry metrics are disabled. The
 * memory profile supplies an in-memory trace store for development, and a production deployment
 * replaces it with a PostgreSQL-backed adapter through the same port.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({IdentityProperties.class, AnswerCacheProperties.class})
public class AnswerApiConfig {

    @Bean
    @ConditionalOnMissingBean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @org.springframework.context.annotation.Profile("!lab")
    @ConditionalOnMissingBean(UserGrantResolver.class)
    public UserGrantResolver userGrantResolver(IdentityProperties properties) {
        return new InMemoryUserGrantResolver(properties.users());
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerRequestMapper answerRequestMapper(
            Clock clock, ObjectProvider<KnowledgeSpaceSchemaRegistry> schemaRegistry,
            @org.springframework.beans.factory.annotation.Value("${rerag.multi-topic-versions:}")
            java.util.Set<String> versions) {
        return new AnswerRequestMapper(clock, schemaRegistry.getIfAvailable(
                KnowledgeSpaceSchemaRegistry::openDefault), versions);
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerResponseMapper answerResponseMapper() {
        return new AnswerResponseMapper();
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerService answerService(ReasoningGraph reasoningGraph,
                                       UserGrantResolver userGrantResolver,
                                       AnswerRequestMapper requestMapper,
                                       AnswerResponseMapper responseMapper,
                                       ObjectProvider<AnswerCache> answerCache,
                                       ObjectProvider<KnowledgeEpoch> knowledgeEpoch,
                                       ObjectProvider<TraceStore> traceStore,
                                       ObjectProvider<MeterRegistry> meterRegistry,
                                       Clock clock,
                                       AnswerCacheProperties cacheProperties,
                                       ObjectProvider<ConversationStore> conversationStore,
                                       ObjectProvider<QueryRewriter> queryRewriter,
                                       ObjectProvider<ContextManager> contextManager,
                                       ObjectProvider<ContextProvider> contextProvider,
                                       ObjectProvider<ContextProperties> contextProperties,
                                       ObjectProvider<TokenEstimator> tokenEstimator) {
        AnswerCache cache = answerCache.getIfAvailable();
        KnowledgeEpoch epoch = knowledgeEpoch.getIfAvailable();
        if ((cache == null) != (epoch == null)) {
            throw new IllegalStateException("AnswerCache and KnowledgeEpoch must be provided"
                    + " together; a cache without an epoch cannot be invalidated and an epoch"
                    + " without a cache is unused");
        }
        return new AnswerService(reasoningGraph, userGrantResolver, requestMapper, responseMapper,
                cache, epoch, traceStore.getIfAvailable(),
                new AnswerMetrics(meterRegistry.getIfAvailable()), clock, cacheProperties,
                conversationStore.getIfAvailable(), queryRewriter.getIfAvailable(),
                contextManager.getIfAvailable(),
                contextProperties.getIfAvailable(ContextProperties::defaults),
                tokenEstimator.getIfAvailable(CharBasedTokenEstimator::new),
                contextProvider.getIfAvailable());
    }

    /** Micrometer-backed context provider failure counter ({@code provider} tag), fail-open. */
    @Bean
    @ConditionalOnMissingBean(ContextMetrics.class)
    public ContextMetrics contextMetrics(ObjectProvider<MeterRegistry> meterRegistry) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        if (registry == null) {
            return ContextMetrics.noop();
        }
        return provider -> {
            if (provider == null || provider.isBlank()) {
                return;
            }
            try {
                registry.counter("rerag.context.provider.failures", "provider", provider)
                        .increment();
            } catch (RuntimeException ignored) {
                // Metrics are diagnostic only and must never change an answer outcome.
            }
        };
    }
}
