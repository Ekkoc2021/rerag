package com.rerag.service.context;

import java.util.Objects;

/** Request passed to a {@link ContextProvider} to load context for one turn. */
public record LoadContextRequest(String conversationId, String userId, String question,
                                 int totalMaxTokens, String summaryVersion) {

    public LoadContextRequest {
        conversationId = requireText(conversationId, "conversationId");
        userId = requireText(userId, "userId");
        Objects.requireNonNull(question, "question");
        if (question.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("question must not contain NUL");
        }
        if (totalMaxTokens <= 0) {
            throw new IllegalArgumentException("totalMaxTokens must be positive");
        }
        if (summaryVersion != null && summaryVersion.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("summaryVersion must not contain NUL");
        }
    }

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
        return value;
    }
}
