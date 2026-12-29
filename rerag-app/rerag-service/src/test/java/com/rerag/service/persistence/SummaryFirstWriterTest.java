package com.rerag.service.persistence;

import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.persistence.entity.ConversationEntity;
import com.rerag.service.persistence.entity.ConversationSummaryEntity;
import com.rerag.service.persistence.mapper.ConversationMapper;
import com.rerag.service.persistence.mapper.ConversationMessageMapper;
import com.rerag.service.persistence.mapper.ConversationSummaryMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class SummaryFirstWriterTest {
    @Test void retryConditionalWriteWhenOlderRowAppearsAfterFirstUpdate() {
        var conversations = mock(ConversationMapper.class);
        var summaries = mock(ConversationSummaryMapper.class);
        var store = new JdbcConversationStore(conversations, mock(ConversationMessageMapper.class), summaries);
        when(conversations.selectById("c")).thenReturn(new ConversationEntity());
        var concurrent = new ConversationSummaryEntity();
        concurrent.setCoveredThroughSeq(2L);
        when(summaries.updateSummary(any())).thenReturn(0, 1);
        when(summaries.selectById("c")).thenReturn(concurrent);

        store.saveSummary(new ConversationSummary("c", 4, "新摘要", "summary", "model", 3, Instant.EPOCH));

        verify(summaries, times(2)).updateSummary(argThat(e -> e.getCoveredThroughSeq() == 4L));
        verify(summaries, never()).insertSummary(any());
    }
}
