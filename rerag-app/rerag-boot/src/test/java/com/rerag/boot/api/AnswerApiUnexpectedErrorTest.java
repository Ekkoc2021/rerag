package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rerag.service.conversation.ConversationIdempotencyConflictException;
import com.rerag.service.conversation.ConversationVersionConflictException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Unexpected failures must become a generic 500: the client gets a stable code and never the
 * internal exception message or stack details.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail",
        "rerag.retrieval.mode=memory"
})
class AnswerApiUnexpectedErrorTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private AnswerService answerService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void returnsAGeneric500WithoutLeakingTheInternalFailure() throws Exception {
        when(answerService.answer(any(), any())).thenThrow(new IllegalStateException("kaboom"));

        MvcResult result = mockMvc.perform(post("/api/v1/answers")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"A 套餐在营业厅办理多少钱？",
                                 "dimensions":{"product":"A","region":"GE","channel":"shop"}}
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("RERAG_INTERNAL_ERROR"))
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("kaboom");
    }

    @Test
    void mapsConversationConflictsAndRequestIdConflictsTo409WithStableCodes() throws Exception {
        doThrow(new ConversationVersionConflictException("internal version detail"))
                .when(answerService).answer(any(), any());
        MvcResult version = mockMvc.perform(post("/api/v1/answers")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"价格？\",\"dimensions\":{}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_CONFLICT"))
                .andReturn();
        assertThat(version.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("internal version detail");

        doThrow(new ConversationIdempotencyConflictException("internal dup detail"))
                .when(answerService).answer(any(), any());
        mockMvc.perform(post("/api/v1/answers")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"价格？\",\"dimensions\":{}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_CONFLICT"));

        doThrow(new RequestIdConflictException()).when(answerService).answer(any(), any());
        mockMvc.perform(post("/api/v1/answers")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"价格？\",\"dimensions\":{}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_ID_CONFLICT"));
    }
}
