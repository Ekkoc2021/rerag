package com.rerag.boot.api;

import com.rerag.service.conversation.ConversationStore;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the conversation management service over the configured {@link ConversationStore}. */
@Configuration(proxyBeanMethods = false)
public class ConversationApiConfig {

    @Bean
    @ConditionalOnMissingBean
    public ConversationService conversationService(ConversationStore conversationStore,
                                                   UserGrantResolver userGrantResolver,
                                                   Clock clock) {
        return new ConversationService(conversationStore, userGrantResolver, clock);
    }
}
