package com.rerag.service.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Shared behavioral contract for {@link ConversationStore} implementations. */
public abstract class ConversationStoreContract {

    protected static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    protected abstract ConversationStore store();

    private static Map<String, String> dims() {
        return Map.of("city", "Tbilisi", "employeeLevel", "gold");
    }

    private static ConversationMessageDraft draft(ConversationMessageRole role, String content) {
        return new ConversationMessageDraft(role, content, dims(), NOW, role == ConversationMessageRole.ASSISTANT
                ? "ANSWER_READY" : null, null, null, null, null, 3);
    }

    private static AppendTurnCommand turn(Conversation conversation, String requestId) {
        ConversationMessageDraft user = draft(ConversationMessageRole.USER, "用户问题");
        ConversationMessageDraft assistant = new ConversationMessageDraft(
                ConversationMessageRole.ASSISTANT, "助手回答", dims(), NOW, "ANSWER_READY",
                null, "[{\"chunkId\":\"c1\"}]", "trace-1", requestId, 5);
        return new AppendTurnCommand(conversation.conversationId(), conversation.userId(),
                conversation.version(), List.of(user, assistant), dims(),
                conversation.updatedAt().plusSeconds(1));
    }

    @Test
    void createsAndFindsAnOwnedActiveConversation() {
        Conversation created = store().create("alice", "  My Chat  ", NOW);

        assertThat(created.conversationId()).isNotBlank();
        assertThat(created.userId()).isEqualTo("alice");
        assertThat(created.title()).isEqualTo("My Chat");
        assertThat(created.lastDimensions()).isEmpty();
        assertThat(created.lastSeq()).isZero();
        assertThat(created.status()).isEqualTo(ConversationStatus.ACTIVE);
        assertThat(created.version()).isZero();
        assertThat(created.createdAt()).isEqualTo(NOW);
        assertThat(created.updatedAt()).isEqualTo(NOW);

        assertThat(store().findById(created.conversationId())).contains(created);
        assertThat(store().findByIdAndOwner(created.conversationId(), "alice"))
                .contains(created);
        assertThat(store().findByIdAndOwner(created.conversationId(), "bob")).isEmpty();
        assertThat(store().findById("missing")).isEmpty();
    }

    @Test
    void blankTitleBecomesNullAndTimestampsAreTruncatedToMicros() {
        Instant nanos = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Conversation created = store().create("alice", "   ", nanos);

        assertThat(created.title()).isNull();
        assertThat(created.createdAt()).isEqualTo(nanos.truncatedTo(ChronoUnit.MICROS));
        assertThat(created.updatedAt()).isEqualTo(nanos.truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    void appendTurnAllocatesMonotonicSequencesAndIncrementsVersionOnce() {
        Conversation created = store().create("alice", "t", NOW);
        AppendTurnResult first = store().appendTurn(turn(created, "req-1"));

        assertThat(first.messages()).hasSize(2);
        assertThat(first.messages().get(0).seq()).isEqualTo(1L);
        assertThat(first.messages().get(0).role()).isEqualTo(ConversationMessageRole.USER);
        assertThat(first.messages().get(0).messageId()).isNotBlank();
        assertThat(first.messages().get(0).createdAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(first.messages().get(1).seq()).isEqualTo(2L);
        assertThat(first.messages().get(1).requestId()).isEqualTo("req-1");
        assertThat(first.messages().get(1).traceId()).isEqualTo("trace-1");
        assertThat(first.messages().get(1).content()).isEqualTo("助手回答");
        assertThat(first.conversation().lastSeq()).isEqualTo(2L);
        assertThat(first.conversation().version()).isEqualTo(1L);
        assertThat(first.conversation().lastDimensions()).isEqualTo(dims());
        assertThat(first.conversation().updatedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(first.conversation().createdAt()).isEqualTo(NOW);

        AppendTurnCommand secondCommand = new AppendTurnCommand(created.conversationId(),
                "alice", first.conversation().version(),
                List.of(draft(ConversationMessageRole.USER, "第二问"),
                        draft(ConversationMessageRole.ASSISTANT, "第二答")),
                Map.of("city", "Batumi"), NOW.plusSeconds(2));
        AppendTurnResult second = store().appendTurn(secondCommand);

        assertThat(second.messages()).extracting(ConversationMessage::seq)
                .containsExactly(3L, 4L);
        assertThat(second.conversation().version()).isEqualTo(2L);
        assertThat(second.conversation().lastSeq()).isEqualTo(4L);
        assertThat(second.conversation().lastDimensions())
                .isEqualTo(Map.of("city", "Batumi"));
        assertThat(store().findById(created.conversationId()))
                .contains(second.conversation());
    }

    @Test
    void listMessagesAndRecentMessagesRespectOffsetsLimitsAndOrder() {
        Conversation created = store().create("alice", null, NOW);
        AppendTurnResult first = store().appendTurn(turn(created, "req-1"));
        AppendTurnResult second = store().appendTurn(new AppendTurnCommand(
                created.conversationId(), "alice", first.conversation().version(),
                List.of(draft(ConversationMessageRole.USER, "q2"),
                        draft(ConversationMessageRole.ASSISTANT, "a2")),
                dims(), NOW.plusSeconds(3)));

        assertThat(store().listMessages(created.conversationId(), 0, 10))
                .extracting(ConversationMessage::seq).containsExactly(1L, 2L, 3L, 4L);
        assertThat(store().listMessages(created.conversationId(), 2, 2))
                .extracting(ConversationMessage::seq).containsExactly(3L, 4L);
        assertThat(store().listMessages(created.conversationId(), 0, 1))
                .extracting(ConversationMessage::seq).containsExactly(1L);
        assertThat(store().listRecentMessages(created.conversationId(), 0, 2))
                .extracting(ConversationMessage::seq).containsExactly(3L, 4L);
        assertThat(store().listRecentMessages(created.conversationId(), 1, 2))
                .extracting(ConversationMessage::seq).containsExactly(3L, 4L);
        assertThat(store().listRecentMessages(created.conversationId(), 2, 10))
                .extracting(ConversationMessage::seq).containsExactly(3L, 4L);
        assertThat(second.conversation().lastSeq()).isEqualTo(4L);
        assertThat(store().listMessages("missing", 0, 10)).isEmpty();
    }

    @Test
    void staleVersionConflictWritesNothing() {
        Conversation created = store().create("alice", null, NOW);
        AppendTurnResult first = store().appendTurn(turn(created, "req-1"));
        AppendTurnCommand stale = new AppendTurnCommand(created.conversationId(), "alice",
                0L, List.of(draft(ConversationMessageRole.USER, "stale")), dims(),
                NOW.plusSeconds(5));

        assertThatThrownBy(() -> store().appendTurn(stale))
                .isInstanceOf(ConversationVersionConflictException.class);

        assertThat(store().findById(created.conversationId()))
                .contains(first.conversation());
        assertThat(store().listMessages(created.conversationId(), 0, 10)).hasSize(2);
    }

    @Test
    void appendAndArchiveEnforceOwnership() {
        Conversation created = store().create("alice", null, NOW);
        AppendTurnCommand foreign = new AppendTurnCommand(created.conversationId(), "bob",
                0L, List.of(draft(ConversationMessageRole.USER, "hi")), dims(),
                NOW.plusSeconds(1));

        assertThatThrownBy(() -> store().appendTurn(foreign))
                .isInstanceOf(ConversationNotFoundException.class);
        assertThatThrownBy(() -> store().archive(created.conversationId(), "bob",
                NOW.plusSeconds(1))).isInstanceOf(ConversationNotFoundException.class);
        assertThatThrownBy(() -> store().archive("missing", "alice", NOW))
                .isInstanceOf(ConversationNotFoundException.class);
        assertThat(store().listMessages(created.conversationId(), 0, 10)).isEmpty();
    }

    @Test
    void requestIdsAreIdempotentWithinAConversationOnly() {
        Conversation first = store().create("alice", null, NOW);
        Conversation second = store().create("alice", null, NOW);
        AppendTurnResult appended = store().appendTurn(turn(first, "req-1"));

        assertThat(store().findByIdempotent(first.conversationId(), "req-1"))
                .contains(appended.messages().get(1));
        assertThat(store().findByIdempotent(first.conversationId(), "missing")).isEmpty();
        ConversationMessageDraft duplicateAssistant = new ConversationMessageDraft(
                ConversationMessageRole.ASSISTANT, "again", dims(), NOW, "ANSWER_READY",
                null, null, null, "req-1", 1);
        AppendTurnCommand duplicate = new AppendTurnCommand(first.conversationId(), "alice",
                appended.conversation().version(),
                List.of(draft(ConversationMessageRole.USER, "again"), duplicateAssistant),
                dims(), NOW.plusSeconds(2));

        assertThatThrownBy(() -> store().appendTurn(duplicate))
                .isInstanceOf(ConversationIdempotencyConflictException.class);
        assertThat(store().listMessages(first.conversationId(), 0, 10)).hasSize(2);

        AppendTurnResult other = store().appendTurn(turn(second, "req-1"));
        assertThat(other.messages()).hasSize(2);
    }

    @Test
    void archiveMarksConversationArchivedAndBlocksFurtherAppends() {
        Conversation created = store().create("alice", null, NOW);
        AppendTurnResult appended = store().appendTurn(turn(created, "req-1"));
        Instant archivedAt = NOW.plusSeconds(10);

        Conversation archived = store().archive(created.conversationId(), "alice", archivedAt);

        assertThat(archived.status()).isEqualTo(ConversationStatus.ARCHIVED);
        assertThat(archived.updatedAt()).isEqualTo(archivedAt);
        assertThat(archived.version()).isEqualTo(appended.conversation().version() + 1);
        assertThat(store().findById(created.conversationId()).orElseThrow().status())
                .isEqualTo(ConversationStatus.ARCHIVED);
        assertThat(store().archive(created.conversationId(), "alice", archivedAt.plusSeconds(1))
                .status()).isEqualTo(ConversationStatus.ARCHIVED);

        AppendTurnCommand afterArchive = new AppendTurnCommand(created.conversationId(), "alice",
                archived.version(), List.of(draft(ConversationMessageRole.USER, "late")),
                dims(), NOW.plusSeconds(20));
        assertThatThrownBy(() -> store().appendTurn(afterArchive))
                .isInstanceOf(ConversationNotFoundException.class);
    }

    @Test
    void summariesRoundTripAndAreReplaced() {
        Conversation created = store().create("alice", null, NOW);
        ConversationSummary first = new ConversationSummary(created.conversationId(), 2L,
                "讨论了订单 \"123\" 与\n换行", "llm-summary-v1", "model-a", 12,
                NOW.plusNanos(1_234));
        store().saveSummary(first);

        assertThat(store().getSummary(created.conversationId())).contains(first);
        assertThat(store().getSummary("missing")).isEmpty();

        ConversationSummary replacement = new ConversationSummary(created.conversationId(), 4L,
                "更新后的摘要", "sliding-window-v1", null, 5, NOW.plusSeconds(30));
        store().saveSummary(replacement);

        assertThat(store().getSummary(created.conversationId())).contains(replacement);
        assertThatThrownBy(() -> store().saveSummary(new ConversationSummary("missing", 1,
                "x", "s", null, 1, NOW)))
                .isInstanceOf(ConversationNotFoundException.class);
    }

    @Test
    void searchIsScopedToConversationAndOwner() {
        Conversation first = store().create("alice", null, NOW);
        AppendTurnResult appended = store().appendTurn(new AppendTurnCommand(
                first.conversationId(), "alice", 0L,
                List.of(draft(ConversationMessageRole.USER, "Order 12345 delivery status"),
                        draft(ConversationMessageRole.ASSISTANT, "Order 12345 is shipping")),
                dims(), NOW.plusSeconds(1)));
        Conversation second = store().create("alice", null, NOW);
        store().appendTurn(new AppendTurnCommand(second.conversationId(), "alice", 0L,
                List.of(draft(ConversationMessageRole.USER, "Order 12345 hidden elsewhere")),
                dims(), NOW.plusSeconds(1)));
        Conversation foreign = store().create("bob", null, NOW);
        store().appendTurn(new AppendTurnCommand(foreign.conversationId(), "bob", 0L,
                List.of(draft(ConversationMessageRole.USER, "Order 12345 foreign")),
                dims(), NOW.plusSeconds(1)));

        List<ConversationMessage> matches = store().searchMessages(first.conversationId(),
                "alice", "12345 order", 5);

        assertThat(matches).extracting(ConversationMessage::messageId)
                .containsExactlyInAnyOrder(appended.messages().get(0).messageId(),
                        appended.messages().get(1).messageId());
        assertThat(store().searchMessages(first.conversationId(), "bob", "12345", 5)).isEmpty();
        assertThat(store().searchMessages(first.conversationId(), "alice", "no-match-zzz", 5))
                .isEmpty();
        assertThat(store().searchMessages(second.conversationId(), "alice", "12345", 1))
                .hasSize(1).allSatisfy(message ->
                        assertThat(message.conversationId()).isEqualTo(second.conversationId()));
    }

    @Test
    void searchReturnsResultsInBalancedDeterministicOrderAndRespectsLimit() {
        Conversation created = store().create("alice", null, NOW);
        AppendTurnResult appended = store().appendTurn(new AppendTurnCommand(
                created.conversationId(), "alice", 0L,
                List.of(draft(ConversationMessageRole.USER, "alpha beta gamma"),
                        draft(ConversationMessageRole.ASSISTANT, "alpha only"),
                        draft(ConversationMessageRole.USER, "alpha beta")),
                dims(), NOW.plusSeconds(2)));

        List<ConversationMessage> matches = store().searchMessages(created.conversationId(),
                "alice", "alpha beta gamma", 2);

        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).messageId()).isEqualTo(appended.messages().get(0).messageId());
    }

    @Test
    void rejectsNulCharactersAndInvalidArguments() {
        assertThatThrownBy(() -> store().create("bad\0user", null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        Conversation created = store().create("alice", null, NOW);
        assertThatThrownBy(() -> {
            ConversationMessageDraft badContent = new ConversationMessageDraft(
                    ConversationMessageRole.USER, "bad\0content", dims(), NOW, null, null, null,
                    null, null, 0);
            store().appendTurn(new AppendTurnCommand(created.conversationId(), "alice", 0L,
                    List.of(badContent), dims(), NOW));
        }).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().saveSummary(new ConversationSummary(
                created.conversationId(), 0, "bad\0summary", "s", null, 0, NOW)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().listMessages(created.conversationId(), -1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().listMessages(created.conversationId(), 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().findById("bad\0id"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void roundTripsLongTextSpecialCharactersAndGenericDimensionValues() {
        Conversation created = store().create("alice", "标题 \"quoted\"", NOW);
        String longText = "长文本".repeat(2000);
        Map<String, String> special = Dimensions.of(Map.of("city", "第比利斯",
                "employeeLevel", "gold"));
        AppendTurnResult appended = store().appendTurn(new AppendTurnCommand(
                created.conversationId(), "alice", 0L,
                List.of(new ConversationMessageDraft(ConversationMessageRole.USER, longText,
                        special, NOW, null, null, null, null, null, 100)),
                special, NOW.plusSeconds(1)));

        Conversation loaded = store().findById(created.conversationId()).orElseThrow();
        assertThat(loaded.title()).isEqualTo("标题 \"quoted\"");
        assertThat(loaded.lastDimensions()).containsEntry("city", "第比利斯");
        ConversationMessage message = store().listMessages(created.conversationId(), 0, 10)
                .get(0);
        assertThat(message.content()).isEqualTo(longText);
        assertThat(message.dimensions()).containsEntry("city", "第比利斯");
        assertThat(appended.messages().get(0).asOf()).isEqualTo(NOW);
        assertThatThrownBy(() -> loaded.lastDimensions().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void messageAsOfTimestampIsTruncatedToMicros() {
        Conversation created = store().create("alice", null, NOW);
        Instant nanos = Instant.parse("2026-06-01T00:00:02.987654321Z");
        ConversationMessageDraft draft = new ConversationMessageDraft(
                ConversationMessageRole.USER, "hi", dims(), nanos, null, null, null, null, null,
                1);
        store().appendTurn(new AppendTurnCommand(created.conversationId(), "alice", 0L,
                List.of(draft), dims(), nanos));

        ConversationMessage message = store().listMessages(created.conversationId(), 0, 10)
                .get(0);
        assertThat(message.asOf()).isEqualTo(nanos.truncatedTo(ChronoUnit.MICROS));
        assertThat(message.createdAt()).isEqualTo(nanos.truncatedTo(ChronoUnit.MICROS));
        assertThat(store().findById(created.conversationId()).orElseThrow().updatedAt())
                .isEqualTo(nanos.truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    void staleSummaryDoesNotOverwriteNewerSummary() {
        Conversation created = store().create("alice", null, NOW);
        store().saveSummary(new ConversationSummary(created.conversationId(), 4L, "新摘要",
                "llm-summary-v1", "model-a", 3, NOW.plusSeconds(4)));
        store().saveSummary(new ConversationSummary(created.conversationId(), 2L, "旧摘要",
                "llm-summary-v1", "model-a", 3, NOW.plusSeconds(2)));
        store().saveSummary(new ConversationSummary(created.conversationId(), 4L, "同序号摘要",
                "llm-summary-v1", "model-a", 3, NOW.plusSeconds(5)));

        assertThat(store().getSummary(created.conversationId()).orElseThrow().summary())
                .isEqualTo("新摘要");
        assertThat(store().getSummary(created.conversationId()).orElseThrow().coveredThroughSeq())
                .isEqualTo(4L);
    }

    @Test
    void concurrentSummariesConvergeToTheHighestCoveredSeq() throws Exception {
        for (int round = 0; round < 3; round++) {
            Conversation created = store().create("alice", null, NOW);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                CountDownLatch start = new CountDownLatch(1);
                Future<?> newer = executor.submit(() -> saveAfter(start,
                        new ConversationSummary(created.conversationId(), 4L, "新摘要",
                                "llm-summary-v1", "model-a", 3, NOW.plusSeconds(4))));
                Future<?> older = executor.submit(() -> saveAfter(start,
                        new ConversationSummary(created.conversationId(), 2L, "旧摘要",
                                "llm-summary-v1", "model-a", 3, NOW.plusSeconds(2))));
                start.countDown();
                newer.get(10, TimeUnit.SECONDS);
                older.get(10, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }

            assertThat(store().getSummary(created.conversationId()).orElseThrow().summary())
                    .isEqualTo("新摘要");
            assertThat(store().getSummary(created.conversationId()).orElseThrow()
                    .coveredThroughSeq()).isEqualTo(4L);
        }
    }

    private void saveAfter(CountDownLatch start, ConversationSummary summary) {
        try {
            start.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
        store().saveSummary(summary);
    }

    @Test
    void storesAndReturnsRequestHashForIdempotentReplay() {
        Conversation created = store().create("alice", null, NOW);
        ConversationMessageDraft user = draft(ConversationMessageRole.USER, "用户问题");
        ConversationMessageDraft assistant = new ConversationMessageDraft(
                ConversationMessageRole.ASSISTANT, "助手回答", dims(), NOW, "ANSWER_READY",
                null, "[{\"chunkId\":\"c1\"}]", "trace-1", "req-hash", 5, "hash-abc");
        AppendTurnResult appended = store().appendTurn(new AppendTurnCommand(
                created.conversationId(), "alice", 0L, List.of(user, assistant), dims(),
                NOW.plusSeconds(1)));

        ConversationMessage found = store().findByIdempotent(created.conversationId(),
                "req-hash").orElseThrow();
        assertThat(found).isEqualTo(appended.messages().get(1));
        assertThat(found.requestId()).isEqualTo("req-hash");
        assertThat(found.requestHash()).isEqualTo("hash-abc");
    }
}
