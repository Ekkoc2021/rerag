package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.reasoning.ReasoningGraph;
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
    @ConditionalOnMissingBean(UserGrantResolver.class)
    public UserGrantResolver userGrantResolver(IdentityProperties properties) {
        return new InMemoryUserGrantResolver(properties.users());
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerRequestMapper answerRequestMapper(Clock clock) {
        return new AnswerRequestMapper(clock);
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
                                       Clock clock,
                                       AnswerCacheProperties cacheProperties) {
        AnswerCache cache = answerCache.getIfAvailable();
        KnowledgeEpoch epoch = knowledgeEpoch.getIfAvailable();
        if ((cache == null) != (epoch == null)) {
            throw new IllegalStateException("AnswerCache and KnowledgeEpoch must be provided"
                    + " together; a cache without an epoch cannot be invalidated and an epoch"
                    + " without a cache is unused");
        }
        return new AnswerService(reasoningGraph, userGrantResolver, requestMapper, responseMapper,
                cache, epoch, clock, cacheProperties);
    }
}
