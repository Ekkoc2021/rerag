package com.rerag.service.persistence;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationIdempotencyConflictException;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationSearch;
import com.rerag.service.conversation.ConversationStatus;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.conversation.ConversationVersionConflictException;
import com.rerag.service.persistence.entity.ConversationEntity;
import com.rerag.service.persistence.entity.ConversationMessageEntity;
import com.rerag.service.persistence.entity.ConversationSummaryEntity;
import com.rerag.service.persistence.mapper.ConversationMapper;
import com.rerag.service.persistence.mapper.ConversationMessageMapper;
import com.rerag.service.persistence.mapper.ConversationSummaryMapper;
import com.rerag.service.retrieval.DimensionsJson;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL/H2-backed {@link ConversationStore} using MyBatis-Plus mappers.
 *
 * <p>An append runs in one transaction: it verifies ownership and the expected optimistic version,
 * updates the conversation header (incrementing the version once), then inserts every message with
 * consecutive sequence numbers. The unique constraints on {@code (conversation_id, seq)} and
 * {@code (conversation_id, request_id)} back up the optimistic lock and idempotency check. Any
 * failure rolls back the whole turn, leaving no partial sequence. Timestamps are truncated to
 * microseconds; NUL characters and blank identifiers are rejected before binding. Summary upserts
 * use the same update-then-insert savepoint pattern as the document catalog.
 *
 * <p>The class is non-final with public transactional methods so Spring CGLIB proxies work.
 */
public class JdbcConversationStore implements ConversationStore {

    private final ConversationMapper conversationMapper;
    private final ConversationMessageMapper messageMapper;
    private final ConversationSummaryMapper summaryMapper;
    private final TransactionTemplate nestedTemplate;

    public JdbcConversationStore(ConversationMapper conversationMapper,
                                 ConversationMessageMapper messageMapper,
                                 ConversationSummaryMapper summaryMapper) {
        this(conversationMapper, messageMapper, summaryMapper, null);
    }

    public JdbcConversationStore(ConversationMapper conversationMapper,
                                 ConversationMessageMapper messageMapper,
                                 ConversationSummaryMapper summaryMapper,
                                 PlatformTransactionManager transactionManager) {
        this.conversationMapper = Objects.requireNonNull(conversationMapper,
                "conversationMapper");
        this.messageMapper = Objects.requireNonNull(messageMapper, "messageMapper");
        this.summaryMapper = Objects.requireNonNull(summaryMapper, "summaryMapper");
        this.nestedTemplate = JdbcNestedUpsert.nestedTemplate(transactionManager);
    }

    @Override
    @Transactional
    public Conversation create(String userId, String title, Instant now) {
        JdbcValidation.requireText(userId, "userId");
        Objects.requireNonNull(now, "now");
        Instant timestamp = JdbcValidation.truncateToMicros(now);
        Conversation conversation = new Conversation(UUID.randomUUID().toString(), userId, title,
                Map.of(), 0L, ConversationStatus.ACTIVE, timestamp, timestamp, 0L);
        conversationMapper.insertConversation(toEntity(conversation));
        return conversation;
    }

    @Override
    public Optional<Conversation> findById(String conversationId) {
        JdbcValidation.requireText(conversationId, "conversationId");
        ConversationEntity entity = conversationMapper.selectById(conversationId);
        return entity == null ? Optional.empty() : Optional.of(toConversation(entity));
    }

    @Override
    public Optional<Conversation> findByIdAndOwner(String conversationId, String userId) {
        JdbcValidation.requireText(conversationId, "conversationId");
        JdbcValidation.requireText(userId, "userId");
        ConversationEntity entity = conversationMapper.selectById(conversationId);
        if (entity == null || !userId.equals(entity.getUserId())) {
            return Optional.empty();
        }
        return Optional.of(toConversation(entity));
    }

    @Override
    @Transactional
    public AppendTurnResult appendTurn(AppendTurnCommand command) {
        Objects.requireNonNull(command, "command");
        ConversationEntity currentEntity = conversationMapper.selectById(command.conversationId());
        Conversation current = requireActiveOwned(currentEntity, command.userId(),
                command.conversationId());
        if (current.version() != command.expectedVersion()) {
            throw new ConversationVersionConflictException(
                    "Conversation version conflict for " + command.conversationId());
        }
        String requestId = requireUniqueRequestId(command);
        Instant now = JdbcValidation.truncateToMicros(command.now());
        long lastSeq = current.lastSeq() + command.messages().size();
        String lastDimensions = DimensionsJson.encode(command.lastDimensions());
        int updated = conversationMapper.updateTurn(command.conversationId(), command.userId(),
                lastSeq, lastDimensions, JdbcValidation.offsetDateTime(now),
                command.expectedVersion());
        if (updated == 0) {
            throw conflictOrNotFound(command.conversationId(), command.userId());
        }
        List<ConversationMessage> appended = new ArrayList<>(command.messages().size());
        long seq = current.lastSeq();
        OffsetDateTime createdAt = JdbcValidation.offsetDateTime(now);
        for (ConversationMessageDraft draft : command.messages()) {
            seq++;
            ConversationMessage message = new ConversationMessage(UUID.randomUUID().toString(),
                    command.conversationId(), seq, draft.role(), draft.content(),
                    draft.dimensions(), draft.asOf(), draft.outcome(), draft.refusalReason(),
                    draft.citationsJson(), draft.traceId(), draft.requestId(),
                    draft.tokenEstimate(), now, draft.requestHash());
            try {
                messageMapper.insertMessage(toMessageEntity(message, createdAt));
            } catch (DuplicateKeyException duplicate) {
                throw new ConversationIdempotencyConflictException(
                        "Conversation message conflicts with an existing turn: " + requestId);
            }
            appended.add(message);
        }
        Conversation conversation = new Conversation(current.conversationId(), current.userId(),
                current.title(), command.lastDimensions(), lastSeq, current.status(),
                current.createdAt(), now, current.version() + 1);
        return new AppendTurnResult(conversation, appended);
    }

    private String requireUniqueRequestId(AppendTurnCommand command) {
        List<String> seen = new ArrayList<>();
        for (ConversationMessageDraft draft : command.messages()) {
            String requestId = draft.requestId();
            if (requestId == null) {
                continue;
            }
            if (seen.contains(requestId)) {
                throw new ConversationIdempotencyConflictException(
                        "Duplicate requestId within one turn");
            }
            seen.add(requestId);
            if (messageMapper.selectByRequestId(command.conversationId(), requestId) != null) {
                throw new ConversationIdempotencyConflictException(
                        "Duplicate requestId in conversation " + command.conversationId());
            }
        }
        return seen.isEmpty() ? null : seen.get(0);
    }

    private RuntimeException conflictOrNotFound(String conversationId, String userId) {
        ConversationEntity reloaded = conversationMapper.selectById(conversationId);
        if (reloaded == null || !userId.equals(reloaded.getUserId())
                || !ConversationStatus.ACTIVE.name().equals(reloaded.getStatus())) {
            return new ConversationNotFoundException();
        }
        return new ConversationVersionConflictException(
                "Conversation version conflict for " + conversationId);
    }

    private Conversation requireActiveOwned(ConversationEntity entity, String userId,
                                            String conversationId) {
        if (entity == null) {
            throw new ConversationNotFoundException();
        }
        Conversation conversation = toConversation(entity);
        if (!conversation.ownedBy(userId)
                || conversation.status() != ConversationStatus.ACTIVE) {
            throw new ConversationNotFoundException();
        }
        return conversation;
    }

    @Override
    public List<ConversationMessage> listMessages(String conversationId, long afterSeq,
                                                  int limit) {
        JdbcValidation.requireText(conversationId, "conversationId");
        requireRange(afterSeq, limit);
        return messageMapper.selectAfter(conversationId, afterSeq, limit).stream()
                .map(JdbcConversationStore::toMessage)
                .toList();
    }

    @Override
    public List<ConversationMessage> listRecentMessages(String conversationId, long afterSeq,
                                                        int limit) {
        JdbcValidation.requireText(conversationId, "conversationId");
        requireRange(afterSeq, limit);
        List<ConversationMessage> descending = messageMapper
                .selectRecentDesc(conversationId, afterSeq, limit).stream()
                .map(JdbcConversationStore::toMessage)
                .toList();
        List<ConversationMessage> ascending = new ArrayList<>(descending);
        ascending.sort((left, right) -> Long.compare(left.seq(), right.seq()));
        return List.copyOf(ascending);
    }

    @Override
    public Optional<ConversationMessage> findByIdempotent(String conversationId,
                                                          String requestId) {
        JdbcValidation.requireText(conversationId, "conversationId");
        JdbcValidation.requireText(requestId, "requestId");
        return Optional.ofNullable(messageMapper.selectByRequestId(conversationId, requestId))
                .map(JdbcConversationStore::toMessage);
    }

    @Override
    public List<ConversationMessage> searchMessages(String conversationId, String userId,
                                                    String query, int limit) {
        JdbcValidation.requireText(conversationId, "conversationId");
        JdbcValidation.requireText(userId, "userId");
        if (limit <= 0 || query == null || query.isBlank()) {
            return List.of();
        }
        ConversationEntity entity = conversationMapper.selectById(conversationId);
        if (entity == null || !userId.equals(entity.getUserId())
                || !ConversationStatus.ACTIVE.name().equals(entity.getStatus())) {
            return List.of();
        }
        List<String> keywords = ConversationSearch.keywords(query);
        if (keywords.isEmpty()) {
            return List.of();
        }
        List<String> patterns = keywords.stream()
                .map(ConversationSearch::likePattern)
                .toList();
        int candidateLimit = Math.min(1_000, Math.max(limit * 10, 50));
        List<ConversationMessage> candidates = messageMapper
                .searchCandidates(conversationId, userId, patterns, candidateLimit).stream()
                .map(JdbcConversationStore::toMessage)
                .toList();
        return ConversationSearch.rankMatches(candidates, keywords, limit);
    }

    @Override
    public Optional<ConversationSummary> getSummary(String conversationId) {
        JdbcValidation.requireText(conversationId, "conversationId");
        ConversationSummaryEntity entity = summaryMapper.selectById(conversationId);
        return entity == null ? Optional.empty() : Optional.of(toSummary(entity));
    }

    @Override
    @Transactional
    public void saveSummary(ConversationSummary summary) {
        Objects.requireNonNull(summary, "summary");
        JdbcValidation.requireText(summary.conversationId(), "conversationId");
        if (conversationMapper.selectById(summary.conversationId()) == null) {
            throw new ConversationNotFoundException();
        }
        ConversationSummaryEntity entity = toSummaryEntity(summary);
        if (summaryMapper.updateSummary(entity) > 0) {
            return;
        }
        // A concurrent first writer can commit a shorter summary between UPDATE and SELECT.
        // Repeat the conditional update in that case. A newer winner still cannot regress.
        var existing = summaryMapper.selectById(summary.conversationId());
        if (existing != null) {
            if (existing.getCoveredThroughSeq() < summary.coveredThroughSeq()) {
                summaryMapper.updateSummary(entity);
            }
            return;
        }
        try {
            if (nestedTemplate == null) {
                summaryMapper.insertSummary(entity);
            } else {
                nestedTemplate.executeWithoutResult(status ->
                        summaryMapper.insertSummary(entity));
            }
        } catch (DuplicateKeyException race) {
            // A concurrent summary was inserted first; update only when ours is newer.
            summaryMapper.updateSummary(entity);
        }
    }

    @Override
    @Transactional
    public Conversation archive(String conversationId, String userId, Instant now) {
        JdbcValidation.requireText(conversationId, "conversationId");
        JdbcValidation.requireText(userId, "userId");
        Objects.requireNonNull(now, "now");
        ConversationEntity entity = conversationMapper.selectById(conversationId);
        if (entity == null || !userId.equals(entity.getUserId())) {
            throw new ConversationNotFoundException();
        }
        Conversation current = toConversation(entity);
        if (current.status() == ConversationStatus.ARCHIVED) {
            return current;
        }
        Instant timestamp = JdbcValidation.truncateToMicros(now);
        int updated = conversationMapper.archive(conversationId, userId,
                JdbcValidation.offsetDateTime(timestamp));
        if (updated == 0) {
            ConversationEntity reloaded = conversationMapper.selectById(conversationId);
            if (reloaded == null || !userId.equals(reloaded.getUserId())) {
                throw new ConversationNotFoundException();
            }
            Conversation latest = toConversation(reloaded);
            if (latest.status() == ConversationStatus.ARCHIVED) {
                return latest;
            }
            throw new ConversationVersionConflictException(
                    "Conversation version conflict for " + conversationId);
        }
        return new Conversation(current.conversationId(), current.userId(), current.title(),
                current.lastDimensions(), current.lastSeq(), ConversationStatus.ARCHIVED,
                current.createdAt(), timestamp, current.version() + 1);
    }

    private static void requireRange(long afterSeq, int limit) {
        if (afterSeq < 0) {
            throw new IllegalArgumentException("afterSeq must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
    }

    private static ConversationEntity toEntity(Conversation conversation) {
        ConversationEntity entity = new ConversationEntity();
        entity.setConversationId(conversation.conversationId());
        entity.setUserId(conversation.userId());
        entity.setTitle(conversation.title());
        entity.setLastDimensions(DimensionsJson.encode(conversation.lastDimensions()));
        entity.setLastSeq(conversation.lastSeq());
        entity.setStatus(conversation.status().name());
        entity.setCreatedAt(JdbcValidation.offsetDateTime(conversation.createdAt()));
        entity.setUpdatedAt(JdbcValidation.offsetDateTime(conversation.updatedAt()));
        entity.setVersion(conversation.version());
        return entity;
    }

    private static Conversation toConversation(ConversationEntity entity) {
        return new Conversation(
                entity.getConversationId(),
                entity.getUserId(),
                entity.getTitle(),
                DimensionsJson.decode(entity.getLastDimensions()),
                entity.getLastSeq(),
                ConversationStatus.valueOf(entity.getStatus()),
                Objects.requireNonNull(JdbcValidation.instant(entity.getCreatedAt()),
                        "created_at"),
                Objects.requireNonNull(JdbcValidation.instant(entity.getUpdatedAt()),
                        "updated_at"),
                entity.getVersion());
    }

    private static ConversationMessageEntity toMessageEntity(ConversationMessage message,
                                                             OffsetDateTime createdAt) {
        ConversationMessageEntity entity = new ConversationMessageEntity();
        entity.setMessageId(message.messageId());
        entity.setConversationId(message.conversationId());
        entity.setSeq(message.seq());
        entity.setRole(message.role().name());
        entity.setContent(message.content());
        entity.setDimensions(DimensionsJson.encode(message.dimensions()));
        entity.setAsOf(JdbcValidation.offsetDateTime(message.asOf()));
        entity.setOutcome(message.outcome());
        entity.setRefusalReason(message.refusalReason());
        entity.setCitations(message.citationsJson());
        entity.setTraceId(message.traceId());
        entity.setRequestId(message.requestId());
        entity.setRequestHash(message.requestHash());
        entity.setTokenEstimate(message.tokenEstimate());
        entity.setCreatedAt(createdAt);
        return entity;
    }

    private static ConversationMessage toMessage(ConversationMessageEntity entity) {
        return new ConversationMessage(
                entity.getMessageId(),
                entity.getConversationId(),
                entity.getSeq(),
                ConversationMessageRole.valueOf(entity.getRole()),
                entity.getContent(),
                DimensionsJson.decode(entity.getDimensions()),
                JdbcValidation.instant(entity.getAsOf()),
                entity.getOutcome(),
                entity.getRefusalReason(),
                entity.getCitations(),
                entity.getTraceId(),
                entity.getRequestId(),
                entity.getTokenEstimate(),
                Objects.requireNonNull(JdbcValidation.instant(entity.getCreatedAt()),
                        "created_at"),
                entity.getRequestHash());
    }

    private static ConversationSummaryEntity toSummaryEntity(ConversationSummary summary) {
        ConversationSummaryEntity entity = new ConversationSummaryEntity();
        entity.setConversationId(summary.conversationId());
        entity.setCoveredThroughSeq(summary.coveredThroughSeq());
        entity.setSummary(summary.summary());
        entity.setStrategy(summary.strategy());
        entity.setModelVersion(summary.modelVersion());
        entity.setTokenCount(summary.tokenCount());
        entity.setUpdatedAt(JdbcValidation.offsetDateTime(summary.updatedAt()));
        return entity;
    }

    private static ConversationSummary toSummary(ConversationSummaryEntity entity) {
        return new ConversationSummary(
                entity.getConversationId(),
                entity.getCoveredThroughSeq(),
                entity.getSummary(),
                entity.getStrategy(),
                entity.getModelVersion(),
                entity.getTokenCount(),
                Objects.requireNonNull(JdbcValidation.instant(entity.getUpdatedAt()),
                        "updated_at"));
    }
}
