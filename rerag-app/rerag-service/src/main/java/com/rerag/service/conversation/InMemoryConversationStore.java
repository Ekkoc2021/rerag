package com.rerag.service.conversation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Process-local reference implementation of {@link ConversationStore}. Every public method is
 * synchronized; conversations are grouped by id with a {@link TreeMap} of messages by sequence.
 * Reads return the immutable domain records, and every mutation applies the same ownership,
 * optimistic version, idempotency, NUL and microsecond-truncation rules as the JDBC adapter.
 */
public final class InMemoryConversationStore implements ConversationStore {

    private final Map<String, StoredConversation> conversations = new HashMap<>();

    @Override
    public synchronized Conversation create(String userId, String title, Instant now) {
        ConversationChecks.requireText(userId, "userId");
        Objects.requireNonNull(now, "now");
        Instant timestamp = ConversationChecks.truncateToMicros(now);
        Conversation conversation = new Conversation(UUID.randomUUID().toString(), userId, title,
                Map.of(), 0L, ConversationStatus.ACTIVE, timestamp, timestamp, 0L);
        conversations.put(conversation.conversationId(), new StoredConversation(conversation));
        return conversation;
    }

    @Override
    public synchronized Optional<Conversation> findById(String conversationId) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        StoredConversation stored = conversations.get(conversationId);
        return stored == null ? Optional.empty() : Optional.of(stored.conversation);
    }

    @Override
    public synchronized Optional<Conversation> findByIdAndOwner(String conversationId,
                                                                 String userId) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        ConversationChecks.requireText(userId, "userId");
        StoredConversation stored = conversations.get(conversationId);
        if (stored == null || !stored.conversation.ownedBy(userId)) {
            return Optional.empty();
        }
        return Optional.of(stored.conversation);
    }

    @Override
    public synchronized AppendTurnResult appendTurn(AppendTurnCommand command) {
        Objects.requireNonNull(command, "command");
        StoredConversation stored = conversations.get(command.conversationId());
        if (stored == null || !stored.conversation.ownedBy(command.userId())
                || stored.conversation.status() != ConversationStatus.ACTIVE) {
            throw new ConversationNotFoundException();
        }
        if (stored.conversation.version() != command.expectedVersion()) {
            throw new ConversationVersionConflictException(
                    "Conversation version conflict for " + command.conversationId());
        }
        List<String> requestIds = requestIds(command);
        for (String requestId : requestIds) {
            if (stored.byRequestId.containsKey(requestId)) {
                throw new ConversationIdempotencyConflictException(
                        "Duplicate requestId in conversation " + command.conversationId());
            }
        }
        Instant now = ConversationChecks.truncateToMicros(command.now());
        long seq = stored.conversation.lastSeq();
        List<ConversationMessage> appended = new ArrayList<>(command.messages().size());
        for (ConversationMessageDraft draft : command.messages()) {
            seq++;
            ConversationMessage message = new ConversationMessage(
                    UUID.randomUUID().toString(), command.conversationId(), seq, draft.role(),
                    draft.content(), draft.dimensions(), draft.asOf(), draft.outcome(),
                    draft.refusalReason(), draft.citationsJson(), draft.traceId(),
                    draft.requestId(), draft.tokenEstimate(), now, draft.requestHash());
            appended.add(message);
        }
        Conversation updated = new Conversation(stored.conversation.conversationId(),
                stored.conversation.userId(), stored.conversation.title(),
                command.lastDimensions(), seq, stored.conversation.status(),
                stored.conversation.createdAt(), now, stored.conversation.version() + 1);
        stored.conversation = updated;
        for (ConversationMessage message : appended) {
            stored.messages.put(message.seq(), message);
            if (message.requestId() != null) {
                stored.byRequestId.put(message.requestId(), message);
            }
        }
        return new AppendTurnResult(updated, appended);
    }

    private static List<String> requestIds(AppendTurnCommand command) {
        List<String> requestIds = new ArrayList<>();
        for (ConversationMessageDraft draft : command.messages()) {
            if (draft.requestId() == null) {
                continue;
            }
            if (requestIds.contains(draft.requestId())) {
                throw new ConversationIdempotencyConflictException(
                        "Duplicate requestId within one turn");
            }
            requestIds.add(draft.requestId());
        }
        return requestIds;
    }

    @Override
    public synchronized List<ConversationMessage> listMessages(String conversationId,
                                                               long afterSeq, int limit) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        requireRange(afterSeq, limit);
        StoredConversation stored = conversations.get(conversationId);
        if (stored == null) {
            return List.of();
        }
        return stored.messages.tailMap(afterSeq, false).values().stream()
                .limit(limit)
                .toList();
    }

    @Override
    public synchronized List<ConversationMessage> listRecentMessages(String conversationId,
                                                                     long afterSeq, int limit) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        requireRange(afterSeq, limit);
        StoredConversation stored = conversations.get(conversationId);
        if (stored == null) {
            return List.of();
        }
        List<ConversationMessage> newestFirst = stored.messages.tailMap(afterSeq, false)
                .descendingMap().values().stream().limit(limit).toList();
        List<ConversationMessage> ascending = new ArrayList<>(newestFirst);
        ascending.sort(Comparator.comparingLong(ConversationMessage::seq));
        return List.copyOf(ascending);
    }

    @Override
    public synchronized Optional<ConversationMessage> findByIdempotent(String conversationId,
                                                                       String requestId) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        ConversationChecks.requireText(requestId, "requestId");
        StoredConversation stored = conversations.get(conversationId);
        return stored == null ? Optional.empty()
                : Optional.ofNullable(stored.byRequestId.get(requestId));
    }

    @Override
    public synchronized List<ConversationMessage> searchMessages(String conversationId,
                                                                 String userId, String query,
                                                                 int limit) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        ConversationChecks.requireText(userId, "userId");
        if (limit <= 0 || query == null || query.isBlank()) {
            return List.of();
        }
        StoredConversation stored = conversations.get(conversationId);
        if (stored == null || !stored.conversation.ownedBy(userId)
                || stored.conversation.status() != ConversationStatus.ACTIVE) {
            return List.of();
        }
        List<String> keywords = ConversationSearch.keywords(query);
        List<ConversationMessage> candidates = stored.messages.values().stream()
                .filter(message -> ConversationSearch.matches(message.content(), keywords))
                .toList();
        return ConversationSearch.rankMatches(candidates, keywords, limit);
    }

    @Override
    public synchronized Optional<ConversationSummary> getSummary(String conversationId) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        StoredConversation stored = conversations.get(conversationId);
        return stored == null ? Optional.empty() : Optional.ofNullable(stored.summary);
    }

    @Override
    public synchronized void saveSummary(ConversationSummary summary) {
        Objects.requireNonNull(summary, "summary");
        StoredConversation stored = conversations.get(summary.conversationId());
        if (stored == null) {
            throw new ConversationNotFoundException();
        }
        if (stored.summary != null
                && summary.coveredThroughSeq() <= stored.summary.coveredThroughSeq()) {
            return;
        }
        stored.summary = summary;
    }

    @Override
    public synchronized Conversation archive(String conversationId, String userId, Instant now) {
        ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        ConversationChecks.requireText(userId, "userId");
        Objects.requireNonNull(now, "now");
        StoredConversation stored = conversations.get(conversationId);
        if (stored == null || !stored.conversation.ownedBy(userId)) {
            throw new ConversationNotFoundException();
        }
        if (stored.conversation.status() == ConversationStatus.ARCHIVED) {
            return stored.conversation;
        }
        Conversation archived = new Conversation(stored.conversation.conversationId(),
                stored.conversation.userId(), stored.conversation.title(),
                stored.conversation.lastDimensions(), stored.conversation.lastSeq(),
                ConversationStatus.ARCHIVED, stored.conversation.createdAt(),
                ConversationChecks.truncateToMicros(now), stored.conversation.version() + 1);
        stored.conversation = archived;
        return archived;
    }

    private static void requireRange(long afterSeq, int limit) {
        if (afterSeq < 0) {
            throw new IllegalArgumentException("afterSeq must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
    }

    private static final class StoredConversation {

        private Conversation conversation;
        private final TreeMap<Long, ConversationMessage> messages = new TreeMap<>();
        private final Map<String, ConversationMessage> byRequestId = new HashMap<>();
        private ConversationSummary summary;

        private StoredConversation(Conversation conversation) {
            this.conversation = conversation;
        }
    }
}
