package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationStoreContract;
import com.rerag.service.conversation.ConversationVersionConflictException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(JdbcPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc"
})
class JdbcConversationStoreTest extends ConversationStoreContract {

    @Autowired
    private ConversationStore conversationStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    protected ConversationStore store() {
        return conversationStore;
    }

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM conversation_summary");
        jdbcTemplate.update("DELETE FROM conversation_message");
        jdbcTemplate.update("DELETE FROM conversation");
    }

    @Test
    void failedAssistantInsertRollsBackTheWholeTurn() {
        Conversation created = conversationStore.create("alice", null, NOW);
        jdbcTemplate.execute("ALTER TABLE conversation_message ADD CONSTRAINT"
                + " chk_conv_boot_fail CHECK (content <> 'FAIL')");
        try {
            ConversationMessageDraft assistant = new ConversationMessageDraft(
                    ConversationMessageRole.ASSISTANT, "FAIL", Map.of(), NOW, "ANSWER_READY",
                    null, null, null, null, 1);
            AppendTurnCommand command = new AppendTurnCommand(created.conversationId(), "alice",
                    0L, List.of(new ConversationMessageDraft(ConversationMessageRole.USER, "ok",
                            Map.of(), NOW, null, null, null, null, null, 1), assistant),
                    Map.of(), NOW.plusSeconds(1));
            assertThatThrownBy(() -> conversationStore.appendTurn(command))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE conversation_message"
                    + " DROP CONSTRAINT chk_conv_boot_fail");
        }

        Conversation reloaded = conversationStore.findById(created.conversationId()).orElseThrow();
        assertThat(reloaded.version()).isZero();
        assertThat(reloaded.lastSeq()).isZero();
        assertThat(conversationStore.listMessages(created.conversationId(), 0, 10)).isEmpty();
    }

    @Test
    void concurrentAppendsWithSameVersionLetExactlyOneSucceed() throws Exception {
        for (int i = 0; i < 5; i++) {
            Conversation created = conversationStore.create("alice", null, NOW);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Callable<Boolean> action = () -> {
                    try {
                        conversationStore.appendTurn(new AppendTurnCommand(
                                created.conversationId(), "alice", 0L,
                                List.of(new ConversationMessageDraft(ConversationMessageRole.USER,
                                        "hi", Map.of(), NOW, null, null, null, null, null, 1)),
                                Map.of(), NOW.plusSeconds(1)));
                        return true;
                    } catch (ConversationVersionConflictException conflict) {
                        return false;
                    }
                };
                Future<Boolean> first = executor.submit(action);
                Future<Boolean> second = executor.submit(action);
                boolean firstWon = first.get();
                boolean secondWon = second.get();
                assertThat(firstWon ^ secondWon).isTrue();
                assertThat(conversationStore.listMessages(created.conversationId(), 0, 10))
                        .hasSize(1);
                assertThat(conversationStore.findById(created.conversationId()).orElseThrow()
                        .version()).isEqualTo(1L);
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void acceptsLongTextValuesAndStoresCascadeOnConversationDelete() {
        Conversation created = conversationStore.create("alice", "t".repeat(500), NOW);
        String longText = "x".repeat(8000);
        AppendTurnResult appended = conversationStore.appendTurn(new AppendTurnCommand(
                created.conversationId(), "alice", 0L,
                List.of(new ConversationMessageDraft(ConversationMessageRole.USER, longText,
                        Map.of(), NOW, null, null, null, null, null, 10)),
                Map.of(), NOW.plusSeconds(1)));
        assertThat(appended.messages().get(0).content()).isEqualTo(longText);
        assertThat(conversationStore.listMessages(created.conversationId(), 0, 1).get(0)
                .content()).isEqualTo(longText);

        jdbcTemplate.update("DELETE FROM conversation WHERE conversation_id = ?",
                created.conversationId());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversation_message"
                + " WHERE conversation_id = ?", Long.class, created.conversationId())).isZero();
    }

    @Test
    void timestampsWithNanosRoundTripTruncated() {
        Instant nanos = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Conversation created = conversationStore.create("alice", null, nanos);
        assertThat(created.createdAt()).isEqualTo(Instant.parse("2026-06-01T00:00:00.123456Z"));
    }
}
