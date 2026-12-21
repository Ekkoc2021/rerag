package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * End-to-end HTTP contract test for the non-streaming answer API. The model is mocked, but the
 * controller, mappers, grant resolution, reasoning graph, in-memory index and exception handler
 * all run as production code.
 */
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
@Import(AnswerApiIntegrationTest.FixedClockConfig.class)
class AnswerApiIntegrationTest {

    private static final String USER = "alice";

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
        // The cache lives for the whole Spring context; isolate every test's questions and seeds.
        answerCache.invalidateAll();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void returnsAVerifiedAnswerWithItsCitationWithoutLeakingFullEvidence() throws Exception {
        seed("shop-current", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult result = answer(USER, request("A 套餐在营业厅办理多少钱？", "A"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("营业厅办理 A 套餐需要 30 GEL [1]。"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("shop-current"))
                .andExpect(jsonPath("$.citations[0].documentVersion").value(1))
                .andExpect(jsonPath("$.citations[0].sourceAnchor").value("catalog/A#shop-current"))
                .andExpect(jsonPath("$.citations[0].text").value("营业厅办理 A 套餐当前资费 30 GEL"))
                .andExpect(jsonPath("$.refusalReason").doesNotExist())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.degradationReason").doesNotExist())
                .andExpect(jsonPath("$.rounds").value(1))
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citations[0].productCode").doesNotExist())
                .andExpect(jsonPath("$.citations[0].region").doesNotExist())
                .andExpect(jsonPath("$.citations[0].channel").doesNotExist())
                .andExpect(jsonPath("$.citations[0].validFrom").doesNotExist())
                .andExpect(jsonPath("$.citations[0].validUntil").doesNotExist())
                .andExpect(jsonPath("$.citations[0].trust").doesNotExist())
                .andExpect(jsonPath("$.subQuestions").doesNotExist())
                .andExpect(jsonPath("$.assessments").doesNotExist())
                .andExpect(jsonPath("$.answerDraft").doesNotExist())
                .andExpect(jsonPath("$.originalAnswer").doesNotExist())
                .andExpect(jsonPath("$.originalRefusalDetail").doesNotExist())
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("grantedSpaces", "validFrom", "validUntil");
    }

    @Test
    void servesADimensionsOnlyRequestWithoutAnyLegacyFields() throws Exception {
        seed("dims-only", "retail", "DIMS", "shop", "营业厅办理 DIMS 套餐当前资费 30 GEL");
        scriptModel(plan("DIMS"), sufficient("e1"),
                answerJson("营业厅办理 DIMS 套餐需要 30 GEL [e1]。", "e1"));

        answer(USER, """
                {"question":"DIMS 套餐在营业厅办理多少钱？",
                 "dimensions":{"product":"DIMS","region":"GE","channel":"shop"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("dims-only"));
    }

    @Test
    void servesASecondIdenticalRequestFromTheCacheWithoutCallingTheModel() throws Exception {
        seed("cache-current", "retail", "CACHE", "shop", "营业厅办理 CACHE 套餐当前资费 30 GEL");
        scriptModel(plan("CACHE"), sufficient("e1"),
                answerJson("营业厅办理 CACHE 套餐需要 30 GEL [e1]。", "e1"));

        MvcResult first = answer(USER, request("CACHE 套餐在营业厅办理多少钱？", "CACHE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.answer").value("营业厅办理 CACHE 套餐需要 30 GEL [1]。"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("cache-current"))
                .andReturn();

        MvcResult second = answer(USER, request("CACHE 套餐在营业厅办理多少钱？", "CACHE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.cached").value(true))
                .andExpect(jsonPath("$.answer").value("营业厅办理 CACHE 套餐需要 30 GEL [1]。"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("cache-current"))
                .andExpect(jsonPath("$.citations[0].text").value("营业厅办理 CACHE 套餐当前资费 30 GEL"))
                .andExpect(jsonPath("$.rounds").value(0))
                .andReturn();

        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String secondBody = second.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<String>read(secondBody, "$.answer"))
                .isEqualTo(JsonPath.<String>read(firstBody, "$.answer"));
        assertThat(JsonPath.<List<String>>read(secondBody, "$.citations[*].chunkId"))
                .isEqualTo(JsonPath.<List<String>>read(firstBody, "$.citations[*].chunkId"));
        assertThat(secondBody).doesNotContain("originalAnswer", "originalRefusalDetail");
        verify(chatModel, times(3)).call(any(Prompt.class));
    }

    @Test
    void doesNotShareCachedAnswersAcrossDifferentGrantedSpaces() throws Exception {
        seed("retail-grant", "retail", "GRA", "shop", "零售价 30 GEL");
        seed("private-grant", "private", "GRA", "shop", "私有价 99 GEL");
        scriptModel(plan("GRA"), sufficient("e1"), answerJson("零售价 30 GEL [e1]。", "e1"),
                plan("GRA"), sufficient("e1"), answerJson("私有价 99 GEL [e1]。", "e1"));

        answer(USER, request("GRA 套餐在营业厅办理多少钱？", "GRA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citations[0].chunkId").value("retail-grant"));

        answer("bob", request("GRA 套餐在营业厅办理多少钱？", "GRA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citations[0].chunkId").value("private-grant"));

        verify(chatModel, times(6)).call(any(Prompt.class));
    }

    @Test
    void doesNotShareCachedAnswersAcrossDifferentAsOfDates() throws Exception {
        seed("date-current", "retail", "DATE", "shop", "30 GEL");
        scriptModel(plan("DATE"), sufficient("e1"), answerJson("需要 30 GEL [e1]。", "e1"),
                plan("DATE"), sufficient("e1"), answerJson("需要 30 GEL [e1]。", "e1"));

        answer(USER, requestWithAsOf("DATE 套餐在营业厅办理多少钱？", "DATE",
                "2026-05-31T12:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false));

        answer(USER, requestWithAsOf("DATE 套餐在营业厅办理多少钱？", "DATE",
                "2026-06-01T12:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false));

        verify(chatModel, times(6)).call(any(Prompt.class));
    }

    @Test
    void refusalsAreNotCachedAndCallTheModelAgain() throws Exception {
        scriptModel(plan("NONE"), unanswerable("知识库中没有该套餐的营业厅资费"),
                plan("NONE"), unanswerable("知识库中没有该套餐的营业厅资费"));

        answer(USER, request("NONE 套餐在营业厅办理多少钱？", "NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.cached").value(false));

        answer(USER, request("NONE 套餐在营业厅办理多少钱？", "NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.cached").value(false));

        assertThat(answerCache.size()).isZero();
        verify(chatModel, times(4)).call(any(Prompt.class));
    }

    @Test
    void rewritesTheOnlyCitedSecondEvidenceToPublicCitationNumberOne() throws Exception {
        seed("a-mark", "retail", "MARK", "shop", "20 GEL");
        seed("b-mark", "retail", "MARK", "shop", "30 GEL", TrustLevel.EXPERIENCE);
        scriptModel(plan("MARK"), sufficient("e1", "e2"),
                answerJson("价格是 30 GEL [e2]。", "e2"));

        answer(USER, request("MARK 套餐在营业厅办理多少钱？", "MARK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("价格是 30 GEL [1]。"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("b-mark"));
    }

    @Test
    void rewritesMarkersInTheReturnedCitationOrder() throws Exception {
        seed("a-rev", "retail", "REV", "shop", "20 GEL");
        seed("b-rev", "retail", "REV", "shop", "30 GEL", TrustLevel.EXPERIENCE);
        scriptModel(plan("REV"), sufficient("e2", "e1"),
                answerJson("B 需要 30 GEL [e2]，A 需要 20 GEL [e1]。", "e2", "e1"));

        answer(USER, request("REV 套餐在营业厅办理多少钱？", "REV"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("B 需要 30 GEL [1]，A 需要 20 GEL [2]。"))
                .andExpect(jsonPath("$.citations.length()").value(2))
                .andExpect(jsonPath("$.citations[0].chunkId").value("b-rev"))
                .andExpect(jsonPath("$.citations[1].chunkId").value("a-rev"));
    }

    @Test
    void refusesWithoutAnswerOrEvidenceWhenTheKnowledgeBaseHasNothing() throws Exception {
        scriptModel(plan("NONE"), unanswerable("知识库中没有该套餐的营业厅资费"));

        answer(USER, request("B 套餐在营业厅办理多少钱？", "NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.rounds").value(1));
    }

    @Test
    void escalatesOutOfScopeQuestionsWithoutAnswerOrEvidence() throws Exception {
        // The deterministic analyze node escalates before planning, so no model call is expected.
        answer(USER, request("合同解除后如何赔偿？", "A"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ESCALATED"))
                .andExpect(jsonPath("$.refusalReason").value("OUT_OF_SCOPE"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.rounds").value(0));
    }

    @Test
    void conflictRefusalCarriesNoAnswerOrEvidence() throws Exception {
        seed("a-conf", "retail", "CONF", "shop", "30 GEL");
        seed("b-conf", "retail", "CONF", "shop", "40 GEL");
        scriptModel(plan("CONF"), conflictJson("e1", "e2"));

        answer(USER, request("CONF 套餐在营业厅办理多少钱？", "CONF"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("CONFLICT"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(false));
    }

    @Test
    void reflectionUnavailableRefusalCarriesAStablePublicDegradationCode() throws Exception {
        scriptModel(plan("REFL"), "这不是评估 JSON");

        answer(USER, request("REFL 套餐在营业厅办理多少钱？", "REFL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("REFLECTION_UNAVAILABLE"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.degradationReason").value("reflection_contract_violation"));
    }

    @Test
    void generationUnavailableRefusalCarriesAStablePublicDegradationCode() throws Exception {
        seed("genv-current", "retail", "GENV", "shop", "30 GEL");
        scriptModel(plan("GENV"), sufficient("e1"), "这不是答案 JSON");

        answer(USER, request("GENV 套餐在营业厅办理多少钱？", "GENV"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("GENERATION_UNAVAILABLE"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.refusalDetail").doesNotExist())
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.degradationReason").value("generation_contract_violation"));
    }

    @Test
    void generationRefusedSanitizesTheModelReason() throws Exception {
        seed("genr-current", "retail", "GENR", "shop", "30 GEL");
        String reason = "证据不足\\n请转人工处理\\n" + "x".repeat(300);
        scriptModel(plan("GENR"), sufficient("e1"),
                "{\"refused\":true,\"reason\":\"" + reason + "\"}");

        MvcResult result = answer(USER, request("GENR 套餐在营业厅办理多少钱？", "GENR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("GENERATION_REFUSED"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.degraded").value(false))
                .andReturn();

        String detail = JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.refusalDetail");
        assertThat(detail).doesNotContain("\n", "\r").startsWith("证据不足 请转人工处理");
        assertThat(detail.length()).isLessThanOrEqualTo(201);
    }

    @Test
    void verificationFailedHidesTheInternalViolationBehindAStableCode() throws Exception {
        seed("ver-current", "retail", "VER", "shop", "30 GEL");
        scriptModel(plan("VER"), sufficient("e1"),
                answerJson("价格是 987654321 GEL [e1]。", "e1"));

        MvcResult result = answer(USER, request("VER 套餐在营业厅办理多少钱？", "VER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("VERIFICATION_FAILED"))
                .andExpect(jsonPath("$.refusalDetail").value("verification_failed"))
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.originalRefusalDetail").doesNotExist())
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<String>read(body, "$.refusalDetail")).isEqualTo("verification_failed");
        assertThat(body).doesNotContain("987654321");
    }

    @Test
    void degradesWithAStablePublicReasonInsteadOfTheEnumName() throws Exception {
        seed("deg-current", "retail", "DEG", "shop", "30 GEL");
        scriptModel("这不是规划 JSON", sufficient("e1"),
                answerJson("营业厅办理 DEG 套餐需要 30 GEL [e1]。", "e1"));

        answer(USER, request("DEG 套餐在营业厅办理多少钱？", "DEG"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.degradationReason").value("planner_contract_violation"));
    }

    @Test
    void rejectsAMissingRequiredFieldWithItsName() throws Exception {
        answer(USER, """
                {"question":"A 套餐在营业厅办理多少钱？"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("product")));
    }

    @Test
    void legacyProductRegionChannelFieldsAreIgnoredAndDoNotSatisfyConfiguredDimensions()
            throws Exception {
        answer(USER, """
                {"question":"A 套餐在营业厅办理多少钱？","productCode":"A","region":"GE",
                 "channel":"shop"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("product")));

        seed("legacy-ignored", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        answer(USER, """
                {"question":"A 套餐在营业厅办理多少钱？","productCode":"A","region":"GE",
                 "channel":"shop","dimensions":{"product":"A","region":"GE","channel":"shop"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"));
    }

    @Test
    void rejectsABlankQuestion() throws Exception {
        answer(USER, request("   ", "A"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("question")));
    }

    @Test
    void rejectsQuestionsContainingNulOrControlCharactersBeforeCallingTheModel()
            throws Exception {
        String dims = "\"dimensions\":{\"product\":\"A\",\"region\":\"GE\","
                + "\"channel\":\"shop\"}";
        answer(USER, "{\"question\":\"A\\u0000B\"," + dims + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("question")));
        answer(USER, "{\"question\":\"A\\u0001B\"," + dims + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("question")));
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void rejectsAQuestionLongerThanTheLimit() throws Exception {
        String question = "A".repeat(2001);

        answer(USER, request(question, "A"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("question")));
    }

    @Test
    void rejectsInvalidDimensionKeysAndOverlongValues() throws Exception {
        String longProduct = "P".repeat(257);

        answer(USER, requestWithDimensions("A 套餐",
                "{\"Product\":\"A\",\"region\":\"GE\",\"channel\":\"shop\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("dimensions")));

        answer(USER, requestWithDimensions("A 套餐",
                "{\"product\":\"" + longProduct + "\",\"region\":\"GE\","
                        + "\"channel\":\"shop\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("dimensions")));
    }

    @Test
    void rejectsANonIsoAsOfValue() throws Exception {
        answer(USER, """
                {"question":"A 套餐在营业厅办理多少钱？",
                 "dimensions":{"product":"A","region":"GE","channel":"shop"},
                 "asOf":"not-a-date"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("asOf")));
    }

    @Test
    void rejectsAMissingUserId() throws Exception {
        answer(null, request("A 套餐在营业厅办理多少钱？", "A"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }

    @Test
    void rejectsAnUnknownUserId() throws Exception {
        answer("mallory", request("A 套餐在营业厅办理多少钱？", "A"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }

    @Test
    void requestBodyCannotWidenTheGrantsResolvedFromTheIdentity() throws Exception {
        seed("a-private-price", "private", "SEC", "shop", "99 GEL");
        seed("z-retail-price", "retail", "SEC", "shop", "30 GEL");
        scriptModel(plan("SEC"), sufficient("e1"),
                answerJson("营业厅办理 SEC 套餐需要 30 GEL [e1]。", "e1"));

        answer(USER, """
                {"question":"SEC 套餐在营业厅办理多少钱？",
                 "dimensions":{"product":"SEC","region":"GE","channel":"shop"},
                 "grantedSpaces":["private"]}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("z-retail-price"))
                .andExpect(jsonPath("$.citations[0].text").value("30 GEL"));
    }

    @Test
    void returns503WhenTheModelCallFailsWithoutLeakingTransportDetails() throws Exception {
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("gateway secret"));

        MvcResult result = answer(USER, request("A 套餐在营业厅办理多少钱？", "A"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_MODEL_INVOCATION_FAILED"))
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("gateway secret");
    }

    private void seed(String chunkId, String space, String productCode, String channel, String text) {
        seed(chunkId, space, productCode, channel, text, TrustLevel.OFFICIAL);
    }

    private void seed(String chunkId, String space, String productCode, String channel, String text,
                      TrustLevel trust) {
        Instant from = FixedClockConfig.NOW.minusSeconds(86_400);
        Instant until = FixedClockConfig.NOW.plusSeconds(86_400);
        EvidenceHit hit = new EvidenceHit(chunkId, 1, "catalog/" + productCode + "#" + chunkId, text,
                java.util.Map.of("product", productCode, "region", "GE", "channel", channel),
                from, until, trust);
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

    private ResultActions answer(String userId, String json) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/answers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);
        if (userId != null) {
            request.header("X-User-Id", userId);
        }
        return mockMvc.perform(request);
    }

    private static String request(String question, String productCode) {
        return requestWithDimensions(question,
                "{\"product\":\"" + productCode + "\",\"region\":\"GE\",\"channel\":\"shop\"}");
    }

    private static String requestWithAsOf(String question, String productCode, String asOf) {
        return "{\"question\":\"" + question + "\",\"dimensions\":"
                + "{\"product\":\"" + productCode + "\",\"region\":\"GE\",\"channel\":\"shop\"},"
                + "\"asOf\":\"" + asOf + "\"}";
    }

    private static String requestWithDimensions(String question, String dimensionsJson) {
        return "{\"question\":\"" + question + "\",\"dimensions\":" + dimensionsJson + "}";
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

    private static String conflictJson(String... evidenceRefs) {
        return "{\"verdict\":\"CONFLICT\",\"evidenceIds\":" + jsonArray(evidenceRefs) + "}";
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
