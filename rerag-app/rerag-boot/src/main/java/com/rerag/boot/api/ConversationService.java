package com.rerag.boot.api;

import com.rerag.service.context.ContextSanitizer;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationStatus;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.observ.PiiRedactor;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * HTTP use cases for conversations: create, list sanitized messages, and soft-delete. Identity
 * and grant resolution mirror the answer API (missing identity or empty grants are 403). Any
 * conversation that is missing, archived, or owned by another identity returns the same 404.
 */
public final class ConversationService {

    static final int MAX_MESSAGES_PER_RESPONSE = 1_000;

    private final ConversationStore conversationStore;
    private final UserGrantResolver userGrantResolver;
    private final Clock clock;

    public ConversationService(ConversationStore conversationStore,
                               UserGrantResolver userGrantResolver, Clock clock) {
        this.conversationStore = Objects.requireNonNull(conversationStore, "conversationStore");
        this.userGrantResolver = Objects.requireNonNull(userGrantResolver, "userGrantResolver");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public ConversationCreateResponse create(String userId, ConversationCreateRequest request) {
        String identity = requireAuthorizedIdentity(userId);
        String title = request == null ? null : sanitizeTitle(request.title());
        Conversation conversation = conversationStore.create(identity, title, clock.instant());
        return new ConversationCreateResponse(conversation.conversationId(),
                conversation.createdAt());
    }

    public ConversationMessagesResponse listMessages(String userId, String conversationId) {
        String identity = requireAuthorizedIdentity(userId);
        String id = requireConversationId(conversationId);
        requireActiveOwned(conversationStore.findByIdAndOwner(id, identity)
                .filter(value -> userGrantResolver.permitsHistory(identity, value.createdAt())));
        List<ConversationMessage> fetched = conversationStore.listMessages(id, 0L,
                MAX_MESSAGES_PER_RESPONSE + 1);
        boolean truncated = fetched.size() > MAX_MESSAGES_PER_RESPONSE;
        List<ConversationMessage> messages = truncated
                ? fetched.subList(0, MAX_MESSAGES_PER_RESPONSE) : fetched;
        List<ConversationMessageResponse> views = messages.stream()
                .map(ConversationService::toView)
                .toList();
        return new ConversationMessagesResponse(id, views, truncated);
    }

    public void delete(String userId, String conversationId) {
        String identity = requireAuthorizedIdentity(userId);
        String id = requireConversationId(conversationId);
        conversationStore.archive(id, identity, clock.instant());
    }

    private void requireActiveOwned(Optional<Conversation> found) {
        found.filter(value -> value.status() == ConversationStatus.ACTIVE)
                .orElseThrow(ConversationNotFoundException::new);
    }

    private String requireAuthorizedIdentity(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new UserNotAuthorizedException("The request identity is missing");
        }
        String identity = userId.strip();
        userGrantResolver.resolve(identity)
                .filter(spaces -> !spaces.isEmpty())
                .orElseThrow(() -> new UserNotAuthorizedException(
                        "The request identity has no granted knowledge spaces"));
        return identity;
    }

    private static String requireConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new ConversationNotFoundException();
        }
        if (conversationId.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException("conversationId", "must not contain NUL");
        }
        return conversationId.strip();
    }

    private static String sanitizeTitle(String title) {
        if (title == null) {
            return null;
        }
        if (title.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException("title", "must not contain NUL");
        }
        String redacted = PiiRedactor.redact(title);
        return ContextSanitizer.truncateCodePoints(redacted, 200);
    }

    private static ConversationMessageResponse toView(ConversationMessage message) {
        Instant asOf = message.asOf();
        return new ConversationMessageResponse(
                message.messageId(),
                message.seq(),
                message.role().name(),
                ContextSanitizer.sanitizeMessage(message.content()),
                message.dimensions(),
                asOf,
                message.outcome(),
                message.refusalReason(),
                message.traceId(),
                message.createdAt());
    }
}
