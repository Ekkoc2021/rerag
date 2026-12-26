package com.rerag.service.reasoning;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Wires the LLM-backed adapters only when the application has a ChatClient. Ordered after
 * {@link ChatClientConfig} so the condition is evaluated against an already registered bean.
 */
@Configuration(proxyBeanMethods = false)
@Order(Ordered.LOWEST_PRECEDENCE)
public class LlmReasoningConfig {

    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnMissingBean(QueryPlanner.class)
    public QueryPlanner llmQueryPlanner(ChatClient chatClient,
            @org.springframework.beans.factory.annotation.Value("${rerag.course-outline:}") String outline) {
        return new LlmQueryPlanner(chatClient, outline);
    }

    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnMissingBean(EvidenceAssessor.class)
    public EvidenceAssessor llmEvidenceAssessor(ChatClient chatClient) {
        return new LlmEvidenceAssessor(chatClient);
    }

    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnMissingBean(AnswerGenerator.class)
    public AnswerGenerator llmAnswerGenerator(ChatClient chatClient) {
        return new LlmAnswerGenerator(chatClient);
    }
}
