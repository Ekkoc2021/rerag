package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.InMemoryConversationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConversationServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final InMemoryConversationStore store = new InMemoryConversationStore();
    private final UserGrantResolver grants = userId -> Optional.of(Set.of("retail"));
    private final ConversationService service = new ConversationService(store, grants, CLOCK);

    @Test
    void listMessagesReportsTruncationWhenMoreThanTheResponseCapExist() {
        Conversation conversation = store.create("alice", null, NOW);
        List<ConversationMessageDraft> drafts = new ArrayList<>();
        for (int index = 1; index <= ConversationService.MAX_MESSAGES_PER_RESPONSE + 1; index++) {
            drafts.add(new ConversationMessageDraft(
                    index % 2 == 1 ? ConversationMessageRole.USER
                            : ConversationMessageRole.ASSISTANT,
                    "消息" + index, Map.of(), NOW, null, null, null, null, null, 1));
        }
        store.appendTurn(new AppendTurnCommand(conversation.conversationId(), "alice", 0L,
                drafts, Map.of(), NOW.plusSeconds(1)));

        ConversationMessagesResponse response = service.listMessages("alice",
                conversation.conversationId());

        assertThat(response.truncated()).isTrue();
        assertThat(response.messages()).hasSize(ConversationService.MAX_MESSAGES_PER_RESPONSE);
        assertThat(response.messages().get(0).seq()).isEqualTo(1L);
    }

    @Test
    void listMessagesIsNotTruncatedAtExactlyTheCap() {
        Conversation conversation = store.create("alice", null, NOW);
        List<ConversationMessageDraft> drafts = new ArrayList<>();
        for (int index = 1; index <= ConversationService.MAX_MESSAGES_PER_RESPONSE; index++) {
            drafts.add(new ConversationMessageDraft(ConversationMessageRole.USER,
                    "消息" + index, Map.of(), NOW, null, null, null, null, null, 1));
        }
        store.appendTurn(new AppendTurnCommand(conversation.conversationId(), "alice", 0L,
                drafts, Map.of(), NOW.plusSeconds(1)));

        ConversationMessagesResponse response = service.listMessages("alice",
                conversation.conversationId());

        assertThat(response.truncated()).isFalse();
        assertThat(response.messages()).hasSize(ConversationService.MAX_MESSAGES_PER_RESPONSE);
    }
}
