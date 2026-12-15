package com.rerag.service.reasoning;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Creates the shared ChatClient. Parsed before {@link LlmReasoningConfig} so the latter's
 * {@code @ConditionalOnBean(ChatClient.class)} sees this definition regardless of classpath scan
 * order.
 */
@Configuration
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ChatClientConfig {

    @Bean
    @ConditionalOnMissingBean(ChatClient.class)
    public ChatClient chatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
