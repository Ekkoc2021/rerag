package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.UpsertOutcome;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * A retrieval backend failure must surface as a 503 service error, not as a business refusal and
 * not with the backend's internal message. Both retrieval ports are supplied so the startup
 * source-consistency check can verify they belong to the same (broken) backend.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail"
})
class AnswerApiRetrievalFailureTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void returns503WithoutLeakingTheRetrievalFailure() throws Exception {
        Deque<String> responses = new ArrayDeque<>(List.of("""
                {"subQuestions":[{"id":"sq-1","text":"营业厅当前价格",
                "searchQuestion":"营业厅当前生效资费","productCode":"A"}]}
                """));
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            String content = responses.pollFirst();
            if (content == null) {
                throw new AssertionError("Unexpected ChatModel call");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
        });

        MvcResult result = mockMvc.perform(post("/api/v1/answers")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"A 套餐在营业厅办理多少钱？",
                                 "dimensions":{"product":"A","region":"GE","channel":"shop"}}
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_RETRIEVAL_UNAVAILABLE"))
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("index down");
    }

    @TestConfiguration
    static class FailingRetrievalConfig {

        private final Object brokenSource = new Object();

        @Bean
        @Primary
        ChunkIndexWriter failingChunkIndexWriter() {
            return new FailingWriter(brokenSource);
        }

        @Bean
        @Primary
        EvidenceRetriever failingEvidenceRetriever() {
            return new FailingRetriever(brokenSource);
        }
    }

    private static final class FailingWriter implements ChunkIndexWriter, RetrievalSourceAware {

        private final Object source;

        private FailingWriter(Object source) {
            this.source = source;
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            throw new UnsupportedOperationException("not used by this test");
        }

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            throw new UnsupportedOperationException("not used by this test");
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            throw new UnsupportedOperationException("not used by this test");
        }

        @Override
        public Object retrievalSource() {
            return source;
        }
    }

    private static final class FailingRetriever implements EvidenceRetriever, RetrievalSourceAware {

        private final Object source;

        private FailingRetriever(Object source) {
            this.source = source;
        }

        @Override
        public List<EvidenceHit> search(EvidenceQuery query) {
            throw new IllegalStateException("index down");
        }

        @Override
        public Object retrievalSource() {
            return source;
        }
    }
}
