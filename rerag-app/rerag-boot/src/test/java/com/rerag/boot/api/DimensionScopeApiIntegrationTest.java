package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.ParserClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * End-to-end proof that a knowledge space configured with generic dimensions works without any
 * product/region/channel fields, while the default legacy schema still enforces them.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.retrieval.mode=memory",
        "rerag.document-api.enabled=true",
        "rerag.identity.users.alice=travel,retail",
        "rerag.identity.users.bob=retail",
        "rerag.identity.users.carol=travel,city-guide",
        "rerag.identity.users.dave=general",
        "rerag.identity.users.erin=open",
        "rerag.knowledge-spaces.spaces.travel.dimensions=city,employeeLevel,expenseType",
        "rerag.knowledge-spaces.spaces.travel.required-dimensions=city,employeeLevel",
        "rerag.knowledge-spaces.spaces.city-guide.dimensions=city",
        "rerag.knowledge-spaces.spaces.city-guide.required-dimensions=city",
        "rerag.knowledge-spaces.spaces.general.dimensions=topic",
        "rerag.knowledge-spaces.spaces.retail.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.retail.required-dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.required-dimensions=product,region,channel"
})
@Import(DimensionScopeApiIntegrationTest.FixedClockConfig.class)
class DimensionScopeApiIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private com.rerag.service.cache.AnswerCache answerCache;

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private ParserClient parserClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        answerCache.invalidateAll();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(parserClient.parse(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> chunks(invocation.getArgument(2)));
    }

    @Test
    void uploadsAndAnswersInAGenericDimensionSpaceWithoutLegacyFields() throws Exception {
        upload("alice", "travel", document("travel-doc", "expense.md",
                "base:格鲁吉亚出差餐费报销标准为 50 GEL", 1L,
                Map.of("city", "Tbilisi", "employeeLevel", "gold",
                        "expenseType", "meal")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value("travel-doc"));

        document("alice", "travel-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dimensions.city").value("Tbilisi"))
                .andExpect(jsonPath("$.dimensions.employeeLevel").value("gold"))
                .andExpect(jsonPath("$.dimensions.expenseType").value("meal"));

        scriptModel(planJson(), sufficient("e1"),
                answerJson("格鲁吉亚出差餐费报销标准为 50 GEL [e1]。", "e1"));

        MvcResult result = answer("alice", """
                {"question":"Tbilisi 出差餐费报销多少？",
                 "dimensions":{"city":" Tbilisi ","employeeLevel":"gold"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("50 GEL")))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("productCode");

        String traceId = JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");
        perform(get("/api/v1/traces/{traceId}", traceId), "alice")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.knowledgeSpaces.length()").value(1))
                .andExpect(jsonPath("$.knowledgeSpaces[0]").value("travel"));
    }

    @Test
    void effectiveSpacesAreNarrowedSoCityOnlyQueriesNeverSearchTravel() throws Exception {
        upload("carol", "travel", document("carol-travel", "expense.md",
                "base:旅行标准 50 GEL", 1L,
                Map.of("city", "Tbilisi", "employeeLevel", "diamond", "expenseType", "meal")))
                .andExpect(status().isCreated());
        upload("carol", "city-guide", document("carol-guide", "guide.md",
                "base:城市指南标准 20 GEL", 1L, Map.of("city", "Tbilisi")))
                .andExpect(status().isCreated());
        scriptModel(planJson(), sufficient("e1"),
                answerJson("城市指南标准为 20 GEL [e1]。", "e1"));

        MvcResult result = answer("carol", """
                {"question":"Tbilisi 城市指南标准是多少？","dimensions":{"city":"Tbilisi"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].citationId").doesNotExist())
                .andExpect(jsonPath("$.citations[0].chunkId").value(
                        org.hamcrest.Matchers.startsWith("carol-guide:")))
                .andReturn();
        String traceId = JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");
        perform(get("/api/v1/traces/{traceId}", traceId), "carol")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.knowledgeSpaces.length()").value(1))
                .andExpect(jsonPath("$.knowledgeSpaces[0]").value("city-guide"));
    }

    @Test
    void emptyDimensionsSearchOnlySpacesWithoutRequiredDimensions() throws Exception {
        upload("dave", "general", document("general-doc", "policy.md",
                "base:通用制度年假为 10 天", 1L, Map.of("topic", "leave")))
                .andExpect(status().isCreated());
        scriptModel(planJson(), sufficient("e1"),
                answerJson("通用制度年假为 10 天 [e1]。", "e1"));

        answer("dave", """
                {"question":"年假有几天？","dimensions":{}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("10 天")));

        answer("bob", """
                {"question":"A 套餐多少钱？","dimensions":{}}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("product")));
    }

    @Test
    void unconfiguredOpenSpaceAcceptsArbitraryAndEmptyDimensions() throws Exception {
        upload("erin", "open", document("open-doc", "policy.md",
                "base:开放空间制度年假为 10 天", 1L,
                Map.of("topic", "leave", "team", "hr")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value("open-doc"));

        document("erin", "open-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dimensions.topic").value("leave"))
                .andExpect(jsonPath("$.dimensions.team").value("hr"));

        scriptModel(planJson(), sufficient("e1"),
                answerJson("开放空间制度年假为 10 天 [e1]。", "e1"),
                planJson(), sufficient("e1"),
                answerJson("开放空间制度年假为 10 天 [e1]。", "e1"));
        answer("erin", """
                {"question":"开放空间年假有几天？",
                 "dimensions":{"topic":"leave","team":"hr"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1));
        answer("erin", """
                {"question":"开放空间年假有几天？"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"));
    }

    @Test
    void rejectsUnknownDimensionsMissingRequiredAndLegacyConflictsWith400() throws Exception {
        answer("alice", """
                {"question":"Tbilisi 出差餐费报销多少？",
                 "dimensions":{"city":"Tbilisi","employeeLevel":"gold","unknown":"x"}}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("unknown")));

        answer("alice", """
                {"question":"Tbilisi 出差餐费报销多少？","dimensions":{"city":"Tbilisi"}}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("employeeLevel")));

        answer("bob", """
                {"question":"A 套餐多少钱？","productCode":"B","region":"GE","channel":"shop"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("product")));

        answer("bob", """
                {"question":"A 套餐多少钱？",
                 "dimensions":{"city":"Tbilisi","employeeLevel":"platinum"}}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        upload("alice", "travel", document("travel-unknown", "expense.md",
                "base:餐费 50 GEL", 1L,
                Map.of("city", "Tbilisi", "employeeLevel", "gold", "product", "A")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("product")));

        upload("alice", "travel", document("travel-missing", "expense.md",
                "base:餐费 50 GEL", 1L, Map.of("city", "Tbilisi")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("employeeLevel")));
    }

    @Test
    void genericDimensionsSeparateCacheEntriesAndParticipateInConflictDetection() throws Exception {
        upload("alice", "travel", document("tbilisi-meal", "expense.md",
                "base:Tbilisi gold 餐费标准为 50 GEL", 1L,
                Map.of("city", "Tbilisi", "employeeLevel", "platinum", "expenseType", "meal")))
                .andExpect(status().isCreated());
        upload("alice", "travel", document("batumi-meal", "expense.md",
                "base:Batumi gold 餐费标准为 45 GEL", 1L,
                Map.of("city", "Batumi", "employeeLevel", "platinum", "expenseType", "meal")))
                .andExpect(status().isCreated());

        scriptModel(planJson(), sufficient("e1"),
                answerJson("Tbilisi 餐费标准为 50 GEL [e1]。", "e1"),
                planJson(), sufficient("e1"),
                answerJson("Batumi 餐费标准为 45 GEL [e1]。", "e1"));
        String tbilisiRequest = """
                {"question":"出差餐费报销多少？",
                 "dimensions":{"city":"Tbilisi","employeeLevel":"platinum"}}
                """;
        String batumiRequest = """
                {"question":"出差餐费报销多少？",
                 "dimensions":{"city":"Batumi","employeeLevel":"platinum"}}
                """;

        answer("alice", tbilisiRequest)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("50 GEL")));
        answer("alice", tbilisiRequest)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(true));
        answer("alice", batumiRequest)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("45 GEL")));

        upload("alice", "travel", document("conflict-a", "expense.md",
                "base:Tbilisi gold meal 标准 60 GEL", 1L,
                Map.of("city", "Tbilisi", "employeeLevel", "platinum", "expenseType", "meal")))
                .andExpect(status().isCreated());
        scriptModel(planJson(), "{\"verdict\":\"CONFLICT\",\"evidenceIds\":[\"e1\",\"e2\"]}");
        answer("alice", """
                {"question":"Tbilisi gold 餐费标准是多少？",
                 "dimensions":{"city":"Tbilisi","employeeLevel":"platinum","expenseType":"meal"}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("CONFLICT"));
    }

    @Test
    void configuredRetailSpaceRejectsMissingDimensionsOnBothApis() throws Exception {
        answer("bob", """
                {"question":"A 套餐多少钱？","dimensions":{"region":"GE","channel":"shop"}}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("product")));

        upload("bob", "retail", document("missing-dim", "tariff.md",
                "base:30 GEL", 1L, Map.of("region", "GE", "channel", "shop")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("product")));

        upload("bob", "retail", document("configured-ok", "tariff.md",
                "base:30 GEL", 1L,
                Map.of("product", "A", "region", "GE", "channel", "shop")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value("configured-ok"));
    }

    private Map<String, Object> document(String documentId, String filename, String content,
                                         Long version, Map<String, Object> dimensions) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("filename", filename);
        body.put("content", content);
        body.put("version", version);
        body.put("dimensions", dimensions);
        return body;
    }

    private ResultActions upload(String userId, String knowledgeBaseId, Object body)
            throws Exception {
        return perform(post("/api/v1/knowledge-bases/{knowledgeBaseId}/documents",
                knowledgeBaseId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), userId);
    }

    private ResultActions document(String userId, String documentId) throws Exception {
        return perform(get("/api/v1/documents/{documentId}", documentId), userId);
    }

    private ResultActions answer(String userId, String json) throws Exception {
        return perform(post("/api/v1/answers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json), userId);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String userId)
            throws Exception {
        if (userId != null) {
            request.header("X-User-Id", userId);
        }
        return mockMvc.perform(request);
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

    private static List<ParsedChunk> chunks(String content) {
        List<ParsedChunk> chunks = new ArrayList<>();
        for (String line : content.lines().filter(value -> !value.isBlank()).toList()) {
            int separator = line.indexOf(':');
            String key = separator < 0 ? line : line.substring(0, separator);
            String text = separator < 0 ? line : line.substring(separator + 1);
            String id = key + "-" + Integer.toUnsignedString(text.hashCode(), 16);
            chunks.add(new ParsedChunk(id, "TABLE_ROW", List.of("资费"), text, "L1-L1"));
        }
        return chunks;
    }

    private static String planJson() {
        return """
                {"subQuestions":[{"id":"sq-1","text":"出差餐费标准",
                "searchQuestion":"Tbilisi 出差餐费标准"}]}
                """;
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

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC);
        }
    }
}
