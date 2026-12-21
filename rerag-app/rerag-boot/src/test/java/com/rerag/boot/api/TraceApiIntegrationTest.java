package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.blankOrNullString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.rerag.service.cache.AnswerCache;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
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
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * HTTP contract for per-answer traces: the answer envelope carries a trace id, and the trace
 * endpoint returns it only to the identity that created it.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail",
        "rerag.identity.users.bob=private",
        "rerag.retrieval.mode=memory"
})
@Import(TraceApiIntegrationTest.FixedClockConfig.class)
class TraceApiIntegrationTest {

    private static final String ALICE = "alice";
    private static final String BOB = "bob";

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ChunkIndexWriter chunkIndexWriter;

    @Autowired
    private AnswerCache answerCache;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        answerCache.invalidateAll();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void aSuccessfulAnswerCarriesATraceIdAndTheOwnerCanReadTheSameTrace() throws Exception {
        seed("trace-current", "TRACE", "营业厅办理 TRACE 套餐当前资费 30 GEL");
        scriptModel(plan("TRACE"), sufficient("e1"),
                answerJson("营业厅办理 TRACE 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult answer = answer(ALICE, request("TRACE 套餐在营业厅办理多少钱？", "TRACE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceId").value(not(blankOrNullString())))
                .andReturn();
        String traceId = JsonPath.read(
                answer.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        trace(traceId, ALICE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceId").value(traceId))
                .andExpect(jsonPath("$.userId").value(ALICE))
                .andExpect(jsonPath("$.knowledgeSpaces[0]").value("retail"))
                .andExpect(jsonPath("$.question").value("TRACE 套餐在营业厅办理多少钱？"))
                .andExpect(jsonPath("$.dimensions.product").value("TRACE"))
                .andExpect(jsonPath("$.dimensions.region").value("GE"))
                .andExpect(jsonPath("$.dimensions.channel").value("shop"))
                .andExpect(jsonPath("$.productCode").doesNotExist())
                .andExpect(jsonPath("$.region").doesNotExist())
                .andExpect(jsonPath("$.channel").doesNotExist())
                .andExpect(jsonPath("$.asOf").value("2026-06-01T00:00:00Z"))
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.rounds").value(1))
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citationCount").value(1))
                .andExpect(jsonPath("$.durationMillis").isNumber())
                .andExpect(jsonPath("$.createdAt").value("2026-06-01T00:00:00Z"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").doesNotExist())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.originalAnswer").doesNotExist())
                .andExpect(jsonPath("$.subQuestions").doesNotExist());
    }

    @Test
    void theTraceResponseIsAWhitelistWithoutAnswerOrCitationFields() throws Exception {
        seed("whitelist-current", "WHITE", "营业厅办理 WHITE 套餐当前资费 30 GEL");
        scriptModel(plan("WHITE"), sufficient("e1"),
                answerJson("营业厅办理 WHITE 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult answer = answer(ALICE, request("WHITE 套餐在营业厅办理多少钱？", "WHITE"))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = JsonPath.read(
                answer.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        MvcResult trace = trace(traceId, ALICE).andExpect(status().isOk()).andReturn();
        Map<String, Object> body = new ObjectMapper().readValue(
                trace.getResponse().getContentAsString(StandardCharsets.UTF_8),
                new TypeReference<Map<String, Object>>() {
                });

        assertThat(body.keySet()).containsExactlyInAnyOrder("traceId", "userId",
                "knowledgeSpaces", "question", "dimensions",
                "asOf", "outcome", "refusalReason", "degraded", "rounds", "cached",
                "citationCount", "durationMillis", "createdAt",
                "conversationId", "messageId", "turnSeq", "rewrittenQuestion",
                "contextStrategy", "summaryVersion", "contextItemCount", "contextTokens",
                "contextDegraded", "rewriteDegraded", "recalledSeqs");
    }

    @Test
    void aRefusalTraceCarriesItsReasonAndNoAnswer() throws Exception {
        scriptModel(plan("NONE"), unanswerable("知识库中没有该套餐的营业厅资费"));

        MvcResult answer = answer(ALICE, request("NONE 套餐在营业厅办理多少钱？", "NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andReturn();
        String traceId = JsonPath.read(
                answer.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        trace(traceId, ALICE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.citationCount").value(0))
                .andExpect(jsonPath("$.answer").doesNotExist());
    }

    @Test
    void aCacheHitTraceHasCachedTrueAndZeroRoundsWithoutCallingTheModel() throws Exception {
        seed("cache-trace-current", "CHIT", "营业厅办理 CHIT 套餐当前资费 30 GEL");
        scriptModel(plan("CHIT"), sufficient("e1"),
                answerJson("营业厅办理 CHIT 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult first = answer(ALICE, request("CHIT 套餐在营业厅办理多少钱？", "CHIT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andReturn();
        MvcResult second = answer(ALICE, request("CHIT 套餐在营业厅办理多少钱？", "CHIT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(true))
                .andReturn();

        String firstTraceId = JsonPath.read(
                first.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");
        String secondTraceId = JsonPath.read(
                second.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");
        assertThat(secondTraceId).isNotEqualTo(firstTraceId);

        trace(secondTraceId, ALICE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(true))
                .andExpect(jsonPath("$.rounds").value(0))
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citationCount").value(1));

        verify(chatModel, times(3)).call(any(Prompt.class));
    }

    @Test
    void anotherUserCannotReadTheTrace() throws Exception {
        seed("other-user-current", "OTHER", "营业厅办理 OTHER 套餐当前资费 30 GEL");
        scriptModel(plan("OTHER"), sufficient("e1"),
                answerJson("营业厅办理 OTHER 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult answer = answer(ALICE, request("OTHER 套餐在营业厅办理多少钱？", "OTHER"))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = JsonPath.read(
                answer.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        MvcResult otherUser = trace(traceId, BOB)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_TRACE_NOT_FOUND"))
                .andReturn();
        MvcResult unknown = trace("00000000-0000-0000-0000-000000000000", ALICE)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_TRACE_NOT_FOUND"))
                .andReturn();

        assertThat(otherUser.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(unknown.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void anOwnerIdentityIsStrippedBeforeTheOwnerComparison() throws Exception {
        seed("strip-current", "STRIP", "营业厅办理 STRIP 套餐当前资费 30 GEL");
        scriptModel(plan("STRIP"), sufficient("e1"),
                answerJson("营业厅办理 STRIP 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult answer = answer("  alice  ", request("STRIP 套餐在营业厅办理多少钱？", "STRIP"))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = JsonPath.read(
                answer.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        trace(traceId, "  alice  ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(ALICE));
    }

    @Test
    void anUnknownTraceIdReturns404() throws Exception {
        trace("00000000-0000-0000-0000-000000000001", ALICE)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_TRACE_NOT_FOUND"));
    }

    @Test
    void aMissingIdentityCannotReadATrace() throws Exception {
        trace("00000000-0000-0000-0000-000000000000", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }

    private void seed(String chunkId, String productCode, String text) {
        Instant from = FixedClockConfig.NOW.minusSeconds(86_400);
        Instant until = FixedClockConfig.NOW.plusSeconds(86_400);
        EvidenceHit hit = new EvidenceHit(chunkId, 1, "catalog/" + productCode + "#" + chunkId,
                text, Map.of("product", productCode, "region", "GE", "channel", "shop"),
                from, until, TrustLevel.OFFICIAL);
        chunkIndexWriter.upsert(new IndexedChunk(hit, "retail"));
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

    private org.springframework.test.web.servlet.ResultActions answer(String userId, String json)
            throws Exception {
        return mockMvc.perform(post("/api/v1/answers")
                .header("X-User-Id", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private org.springframework.test.web.servlet.ResultActions trace(String traceId, String userId)
            throws Exception {
        var request = get("/api/v1/traces/{traceId}", traceId);
        if (userId != null) {
            request.header("X-User-Id", userId);
        }
        return mockMvc.perform(request);
    }

    private static String request(String question, String productCode) {
        return "{\"question\":\"" + question
                + "\",\"dimensions\":{\"product\":\"" + productCode
                + "\",\"region\":\"GE\",\"channel\":\"shop\"}}";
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

    @TestConfiguration
    static class FixedClockConfig {

        static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
