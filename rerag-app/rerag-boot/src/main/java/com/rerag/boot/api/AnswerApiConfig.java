package com.rerag.boot.api;

import com.rerag.service.reasoning.ReasoningGraph;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the answer API and its development identity resolver. The resolver is fail-closed and is
 * intended for local use only; a production deployment replaces {@link UserGrantResolver} with an
 * identity-provider-backed implementation through {@link ConditionalOnMissingBean}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IdentityProperties.class)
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
                                       AnswerResponseMapper responseMapper) {
        return new AnswerService(reasoningGraph, userGrantResolver, requestMapper, responseMapper);
    }
}
