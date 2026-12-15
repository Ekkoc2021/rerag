package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ChatClientConfigTest {

    @Test
    void registersOneChatClientFromTheAutoConfiguredBuilder() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ToolCallingAutoConfiguration.class, ChatClientAutoConfiguration.class))
                .withBean(ChatModel.class, () -> mock(ChatModel.class))
                .withUserConfiguration(ChatClientConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ChatClient.Builder.class);
                    assertThat(context).hasSingleBean(ChatClient.class);
                    assertThat(context.getBean(ChatClient.class)).isNotNull();
                });
    }

    @Test
    void aCustomChatClientIsNotReplaced() {
        ChatClient custom = mock(ChatClient.class);

        new ApplicationContextRunner()
                .withUserConfiguration(ChatClientConfig.class)
                .withBean(ChatClient.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasSingleBean(ChatClient.class);
                    assertThat(context.getBean(ChatClient.class)).isSameAs(custom);
                });
    }
}
