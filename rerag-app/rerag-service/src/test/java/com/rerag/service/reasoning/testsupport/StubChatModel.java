package com.rerag.service.reasoning.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Mocked {@link ChatModel} that returns pre-canned assistant contents in call order and records
 * every prompt. Tests use it to exercise the real ChatClient without a network call.
 */
public final class StubChatModel {

    private final ChatModel model = mock(ChatModel.class);
    private final Deque<String> responses;
    private final List<Prompt> prompts = new ArrayList<>();

    public StubChatModel(String... contents) {
        this.responses = new ArrayDeque<>(List.of(contents));
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            prompts.add(invocation.getArgument(0));
            String content = responses.pollFirst();
            if (content == null) {
                throw new AssertionError("Unexpected ChatModel call");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
        });
    }

    public ChatModel model() {
        return model;
    }

    public List<Prompt> prompts() {
        return List.copyOf(prompts);
    }

    /** A mocked model whose invocation always fails at the transport layer. */
    public static ChatModel failingWith(RuntimeException failure) {
        ChatModel failing = mock(ChatModel.class);
        when(failing.getOptions()).thenReturn(ChatOptions.builder().build());
        when(failing.call(any(Prompt.class))).thenThrow(failure);
        return failing;
    }
}
