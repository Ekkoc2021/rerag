package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationStore;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail",
        "rerag.identity.users.bob=private",
        "rerag.retrieval.mode=memory"
})
@Import(ConversationApiIntegrationTest.FixedClockConfig.class)
class ConversationApiIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ConversationStore conversationStore;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void createsConversationWithOptionalTitleAndSanitizesTitle() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"客服 13800138000\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.conversationId").isNotEmpty())
                .andExpect(jsonPath("$.createdAt").value("2026-06-01T00:00:00Z"))
                .andReturn();

        String conversationId = JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.conversationId");
        Conversation stored = conversationStore.findById(conversationId).orElseThrow();
        assertThat(stored.userId()).isEqualTo("alice");
        assertThat(stored.title()).isEqualTo("客服 [手机号]");
        assertThat(stored.status().name()).isEqualTo("ACTIVE");

        mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.conversationId").isNotEmpty());
    }

    @Test
    void missingIdentityOrUnknownUserIsForbidden() throws Exception {
        mockMvc.perform(post("/api/v1/conversations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
        mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", "mallory")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", "any-id"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
        mockMvc.perform(delete("/api/v1/conversations/{id}", "any-id"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }

    @Test
    void listsSanitizedMessagesOnlyForTheOwnerAndReturns404Otherwise() throws Exception {
        String conversationId = createConversation("alice");
        Conversation conversation = conversationStore.findById(conversationId).orElseThrow();
        AppendTurnCommand command = new AppendTurnCommand(conversationId, "alice",
                conversation.version(), List.of(
                new ConversationMessageDraft(ConversationMessageRole.USER,
                        "手机 13800138000 邮箱 alice@example.com", Map.of("city", "Tbilisi"),
                        NOW, null, null, null, null, null, 3),
                new ConversationMessageDraft(ConversationMessageRole.ASSISTANT,
                        "已收到", Map.of("city", "Tbilisi"), NOW, "ANSWER_READY", null,
                        "[{\"chunkId\":\"c1\"}]", "trace-1", null, 2)),
                Map.of("city", "Tbilisi"), NOW.plusSeconds(1));
        conversationStore.appendTurn(command);

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                        .header("X-User-Id", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].seq").value(1))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].content")
                        .value("手机 [手机号] 邮箱 [邮箱]"))
                .andExpect(jsonPath("$.messages[0].dimensions.city").value("Tbilisi"))
                .andExpect(jsonPath("$.messages[1].seq").value(2))
                .andExpect(jsonPath("$.messages[1].outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.messages[1].traceId").value("trace-1"));

        String otherUser = mockMvc.perform(get("/api/v1/conversations/{id}/messages",
                        conversationId).header("X-User-Id", "bob"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String missing = mockMvc.perform(get("/api/v1/conversations/{id}/messages",
                        "missing").header("X-User-Id", "alice"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(otherUser).isEqualTo(missing);
    }

    @Test
    void deleteIsOwnerOnlyAndArchivedConversationsDisappear() throws Exception {
        String conversationId = createConversation("alice");

        mockMvc.perform(delete("/api/v1/conversations/{id}", conversationId)
                        .header("X-User-Id", "bob"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"));

        mockMvc.perform(delete("/api/v1/conversations/{id}", conversationId)
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"));
        assertThat(conversationStore.findById(conversationId).orElseThrow().status().name())
                .isEqualTo("ARCHIVED");
    }

    private String createConversation(String userId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.conversationId");
    }

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
