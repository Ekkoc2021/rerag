package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.rerag.service.cache.AnswerCache;
import com.rerag.service.context.ContextBundle;
import com.rerag.service.context.ContextItem;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.RewrittenQuery;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail",
        "rerag.identity.users.bob=private",
        "rerag.retrieval.mode=memory",
        "rerag.knowledge-spaces.spaces.retail.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.retail.required-dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.required-dimensions=product,region,channel"
})
@Import(MultiTurnConversationIntegrationTest.TestConfig.class)
class MultiTurnConversationIntegrationTest {

    private static final String FULL_DIMS_A =
            "{\"product\":\"A\",\"region\":\"GE\",\"channel\":\"shop\"}";
    private static final String FULL_DIMS_NONE =
            "{\"product\":\"NONE\",\"region\":\"GE\",\"channel\":\"shop\"}";

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ChunkIndexWriter chunkIndexWriter;

    @Autowired
    private AnswerCache answerCache;

    @Autowired
    private ScriptedQueryRewriter rewriter;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        answerCache.invalidateAll();
        rewriter.reset();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void followUpRewriteUsesHistoryContextAndCitesOnlyCurrentEvidence() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        seed("online-a", "retail", "A", "online", "线上办理 A 套餐当前资费 25 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？", "A 套餐在线上办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"),
                plan("A"), sufficient("e1"),
                answerJson("线上办理 A 套餐需要 25 GEL [e1]。", "e1"));
        String conversationId = createConversation();

        MvcResult first = answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A,
                conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("营业厅办理 A 套餐需要 30 GEL [1]。"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("shop-a"))
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.messageId").isNotEmpty())
                .andExpect(jsonPath("$.rewrittenQuestion").value("A 套餐在营业厅办理多少钱？"))
                .andReturn();
        String firstMessageId = JsonPath.read(
                first.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.messageId");

        MvcResult second = answer("alice", answerBody("那线上呢？", "{\"channel\":\"online\"}",
                conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("线上办理 A 套餐需要 25 GEL [1]。"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("online-a"))
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.messageId").isNotEmpty())
                .andExpect(jsonPath("$.rewrittenQuestion").value("A 套餐在线上办理多少钱？"))
                .andReturn();
        String secondBody = second.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String secondMessageId = JsonPath.read(secondBody, "$.messageId");
        String secondTraceId = JsonPath.read(secondBody, "$.traceId");
        assertThat(secondMessageId).isNotEqualTo(firstMessageId);

        assertThat(rewriter.invocations()).hasSize(2);
        Invocation secondRewrite = rewriter.invocations().get(1);
        assertThat(secondRewrite.question()).isEqualTo("那线上呢？");
        assertThat(secondRewrite.context().items()).extracting(ContextItem::text)
                .anyMatch(text -> text.contains("A 套餐在营业厅办理多少钱？"))
                .anyMatch(text -> text.contains("营业厅办理 A 套餐需要 30 GEL [1]。"))
                .noneMatch(text -> text.contains("那线上呢？"));

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(6)).call(prompts.capture());
        assertThat(prompts.getAllValues().stream().map(Prompt::getContents)
                .collect(Collectors.joining("\n")))
                .contains("A 套餐在线上办理多少钱？");

        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(4))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].seq").value(1))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].seq").value(2))
                .andExpect(jsonPath("$.messages[2].role").value("USER"))
                .andExpect(jsonPath("$.messages[2].seq").value(3))
                .andExpect(jsonPath("$.messages[2].content").value("那线上呢？"))
                .andExpect(jsonPath("$.messages[2].dimensions.channel").value("online"))
                .andExpect(jsonPath("$.messages[2].dimensions.product").value("A"))
                .andExpect(jsonPath("$.messages[3].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[3].seq").value(4))
                .andExpect(jsonPath("$.messages[3].content")
                        .value("线上办理 A 套餐需要 25 GEL [1]。"))
                .andExpect(jsonPath("$.messages[3].outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.messages[3].traceId").value(secondTraceId));

        trace("alice", secondTraceId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.messageId").value(secondMessageId))
                .andExpect(jsonPath("$.turnSeq").value(4))
                .andExpect(jsonPath("$.question").value("那线上呢？"))
                .andExpect(jsonPath("$.rewrittenQuestion").value("A 套餐在线上办理多少钱？"))
                .andExpect(jsonPath("$.contextStrategy").value(
                        org.hamcrest.Matchers.containsString("recent")))
                .andExpect(jsonPath("$.contextItemCount").value(
                        org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.contextTokens").value(
                        org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.contextDegraded").value(false))
                .andExpect(jsonPath("$.rewriteDegraded").value(false));
    }

    @Test
    void omittedDimensionsInheritTheLastValidatedConversationDimensions() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？", "A 套餐在营业厅办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"),
                plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        String conversationId = createConversation();

        answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A, conversationId,
                null)).andExpect(status().isOk());
        answer("alice", answerBody("这个套餐多少钱？", null, conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("shop-a"));
    }

    @Test
    void ownershipMissingIdentityAndUnknownConversationAreRejectedBeforeCallingTheModel()
            throws Exception {
        String conversationId = createConversation();

        answer("bob", answerBody("A 套餐多少钱？", FULL_DIMS_A, conversationId, null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"));
        answer("alice", answerBody("A 套餐多少钱？", FULL_DIMS_A, "missing", null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_CONVERSATION_NOT_FOUND"));
        answer(null, answerBody("A 套餐多少钱？", FULL_DIMS_A, conversationId, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
        verify(chatModel, never()).call(any(Prompt.class));
        assertThat(rewriter.invocations()).isEmpty();
    }

    @Test
    void historyNumbersAreNeverUsedAsEvidenceAndDoNotPreventRefusal() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？", "NONE 套餐在营业厅办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"),
                plan("NONE"), unanswerable("知识库中没有 NONE 套餐的营业厅资费"));
        String conversationId = createConversation();

        MvcResult first = answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A,
                conversationId, null)).andExpect(status().isOk()).andReturn();
        assertThat(first.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("30 GEL");

        MvcResult second = answer("alice", answerBody("刚才那个价格是多少？", FULL_DIMS_NONE,
                conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andReturn();

        String body = second.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("30 GEL");
        assertThat(rewriter.invocations()).hasSize(2);
        assertThat(rewriter.invocations().get(1).context().items())
                .extracting(ContextItem::text)
                .anyMatch(text -> text.contains("30 GEL"));
    }

    @Test
    void piiIsRedactedBeforeMessagePersistenceAndInTheTrace() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        String conversationId = createConversation();

        MvcResult result = answer("alice",
                answerBody("A 套餐 13800138000 在营业厅多少钱？", FULL_DIMS_A, conversationId,
                        null))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        MvcResult messages = messages("alice", conversationId)
                .andExpect(status().isOk())
                .andReturn();
        String messagesBody = messages.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(messagesBody).doesNotContain("13800138000").contains("[手机号]");

        MvcResult trace = trace("alice", traceId).andExpect(status().isOk()).andReturn();
        String traceBody = trace.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(traceBody).doesNotContain("13800138000").contains("[手机号]");
    }

    @Test
    void duplicateRequestIdReturnsTheCompletedTurnWithoutCallingTheModelAgain()
            throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        String conversationId = createConversation();
        String body = answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A, conversationId,
                "req-1");

        MvcResult first = answer("alice", body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messageId").isNotEmpty())
                .andReturn();
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String messageId = JsonPath.read(firstBody, "$.messageId");
        String answerText = JsonPath.read(firstBody, "$.answer");

        answer("alice", body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.messageId").value(messageId))
                .andExpect(jsonPath("$.answer").value(answerText))
                .andExpect(jsonPath("$.cached").value(true))
                .andExpect(jsonPath("$.citations[0].chunkId").value("shop-a"));

        verify(chatModel, times(3)).call(any(Prompt.class));
        assertThat(rewriter.invocations()).hasSize(1);
        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2));
    }

    @Test
    void sameRequestIdWithDifferentPayloadIsRejectedWith409AndInvalidRetryWith400()
            throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        String conversationId = createConversation();

        answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A, conversationId,
                "req-conflict"))
                .andExpect(status().isOk());

        answer("alice", answerBody("另一个问题？", FULL_DIMS_A, conversationId,
                "req-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_ID_CONFLICT"));

        answer("alice", "{\"question\":\"A\\u0000B\",\"dimensions\":" + FULL_DIMS_A
                        + ",\"conversationId\":\"" + conversationId + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString("question")));

        verify(chatModel, times(3)).call(any(Prompt.class));
        assertThat(rewriter.invocations()).hasSize(1);
        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2));
    }

    @Test
    void nulOrControlQuestionIsRejectedBeforeConversationRewriteOrPersistence() throws Exception {
        String conversationId = createConversation();

        answer("alice", "{\"question\":\"A\\u0000B\",\"dimensions\":" + FULL_DIMS_A
                        + ",\"conversationId\":\"" + conversationId + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
        answer("alice", "{\"question\":\"A\\u0001B\",\"dimensions\":" + FULL_DIMS_A
                        + ",\"conversationId\":\"" + conversationId + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        verify(chatModel, never()).call(any(Prompt.class));
        assertThat(rewriter.invocations()).isEmpty();
        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(0));
    }

    private void seed(String chunkId, String space, String productCode, String channel,
                      String text) {
        Instant from = TestConfig.NOW.minusSeconds(86_400);
        Instant until = TestConfig.NOW.plusSeconds(86_400);
        EvidenceHit hit = new EvidenceHit(chunkId, 1, "catalog/" + productCode + "#" + chunkId,
                text, Map.of("product", productCode, "region", "GE", "channel", channel),
                from, until, TrustLevel.OFFICIAL);
        chunkIndexWriter.upsert(new IndexedChunk(hit, space));
    }

    private void scriptModel(String... contents) {
        Deque<String> responses = new ArrayDeque<>(List.of(contents));
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            String content = responses.pollFirst();
            if (content == null) {
                throw new AssertionError("Unexpected ChatModel call");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
        });
    }

    private String createConversation() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.conversationId");
    }

    private ResultActions answer(String userId, String body) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/answers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (userId != null) {
            request.header("X-User-Id", userId);
        }
        return mockMvc.perform(request);
    }

    private ResultActions messages(String userId, String conversationId) throws Exception {
        return mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                .header("X-User-Id", userId));
    }

    private ResultActions trace(String userId, String traceId) throws Exception {
        return mockMvc.perform(get("/api/v1/traces/{traceId}", traceId)
                .header("X-User-Id", userId));
    }

    private static String answerBody(String question, String dimensionsJson,
                                     String conversationId, String requestId) {
        StringBuilder body = new StringBuilder("{\"question\":\"").append(question).append('"');
        if (dimensionsJson != null) {
            body.append(",\"dimensions\":").append(dimensionsJson);
        }
        if (conversationId != null) {
            body.append(",\"conversationId\":\"").append(conversationId).append('"');
        }
        if (requestId != null) {
            body.append(",\"requestId\":\"").append(requestId).append('"');
        }
        return body.append('}').toString();
    }

    private static String plan(String productCode) {
        return """
                {"subQuestions":[{"id":"sq-1","text":"营业厅当前价格",
                "searchQuestion":"营业厅当前生效资费","productCode":"%s"}]}
                """.formatted(productCode);
    }

    private static String sufficient(String... evidenceRefs) {
        return "{\"verdict\":\"SUFFICIENT\",\"evidenceIds\":" + jsonArray(evidenceRefs) + "}";
    }

    private static String answerJson(String text, String... evidenceRefs) {
        return "{\"answer\":\"" + text + "\",\"evidenceIds\":" + jsonArray(evidenceRefs) + "}";
    }

    private static String jsonArray(String... values) {
        return Arrays.stream(values)
                .map(value -> "\"" + value + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String unanswerable(String reason) {
        return "{\"verdict\":\"UNANSWERABLE\",\"reason\":\"" + reason + "\"}";
    }

    record Invocation(String question, ContextBundle context) {
    }

    static class ScriptedQueryRewriter implements QueryRewriter {

        private final Deque<RewrittenQuery> responses = new ArrayDeque<>();
        private final List<Invocation> invocations = new ArrayList<>();

        void enqueue(String... questions) {
            for (String question : questions) {
                responses.addLast(new RewrittenQuery(question, "scripted", false));
            }
        }

        void reset() {
            responses.clear();
            invocations.clear();
        }

        List<Invocation> invocations() {
            return List.copyOf(invocations);
        }

        @Override
        public RewrittenQuery rewrite(String question, ContextBundle context) {
            invocations.add(new Invocation(question, context));
            RewrittenQuery next = responses.pollFirst();
            return next == null ? new RewrittenQuery(question, "scripted", false) : next;
        }
    }

    @TestConfiguration
    static class TestConfig {

        static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

        @Bean
        ScriptedQueryRewriter scriptedQueryRewriter() {
            return new ScriptedQueryRewriter();
        }

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
