package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.InMemoryDocumentCatalog;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.persistence.PersistenceValidationException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Catalog write failures after a successful publish must not make an existing version
 * unanswerable. The service rolls back only when the ingest actually wrote or replaced index
 * state; an idempotent replay is left untouched.
 *
 * <p>Known limitation: when the failed write belongs to a new version, rollback withdraws that new
 * version but cannot restore old shared chunks that the new version had already replaced.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.retrieval.mode=memory",
        "rerag.document-api.enabled=true",
        "rerag.identity.users.alice=retail"
})
class DocumentApiCatalogFailureTest {

    @Autowired
    private WebApplicationContext context;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final InMemoryDocumentCatalog delegate = new InMemoryDocumentCatalog();

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private ParserClient parserClient;

    @MockitoBean
    private DocumentCatalog documentCatalog;

    private MockMvc mockMvc;

    private boolean failSaves;

    private PersistenceValidationException validationFailure;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        failSaves = false;
        validationFailure = null;
        when(parserClient.parse(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> chunks(invocation.getArgument(2)));
        when(documentCatalog.latest(anyString()))
                .thenAnswer(invocation -> delegate.latest(invocation.<String>getArgument(0)));
        when(documentCatalog.find(anyString(), anyLong()))
                .thenAnswer(invocation -> delegate.find(invocation.<String>getArgument(0),
                        invocation.<Long>getArgument(1)));
        when(documentCatalog.listByDocument(anyString()))
                .thenAnswer(invocation -> delegate.listByDocument(
                        invocation.<String>getArgument(0)));
        when(documentCatalog.listByKnowledgeSpace(anyString()))
                .thenAnswer(invocation -> delegate.listByKnowledgeSpace(
                        invocation.<String>getArgument(0)));
        doAnswer(invocation -> {
            if (validationFailure != null) {
                throw validationFailure;
            }
            if (failSaves) {
                throw new IllegalStateException("catalog down");
            }
            delegate.save(invocation.<DocumentMetadata>getArgument(0),
                    invocation.<Set<String>>getArgument(1),
                    invocation.<Instant>getArgument(2));
            return null;
        }).when(documentCatalog).save(any(), any(), any());
        doAnswer(invocation -> {
            delegate.remove(invocation.<String>getArgument(0),
                    invocation.<Long>getArgument(1));
            return null;
        }).when(documentCatalog).remove(anyString(), anyLong());
    }

    @Test
    void catalogSaveFailureForANewDocumentRollsBackThePublishedVersionAndReturns503()
            throws Exception {
        failSaves = true;

        MvcResult uploadResult = upload("alice", "retail",
                document("catalog-failure-doc", "CATFA", 1L, baseLine("CATFA")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_CATALOG_UNAVAILABLE"))
                .andReturn();
        assertThat(uploadResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("catalog down");

        mockMvc.perform(get("/api/v1/documents/catalog-failure-doc")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNotFound());

        scriptModel(plan("CATFA"), unanswerable("知识库中没有该套餐的营业厅资费"));
        answer("alice", "CATFA 套餐在营业厅办理多少钱？", "CATFA")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.citations").isEmpty());
    }

    @Test
    void catalogValidationFailureMapsTo400AndRollsBackThePublishedVersion() throws Exception {
        validationFailure = new PersistenceValidationException("validation secret");

        MvcResult uploadResult = upload("alice", "retail",
                document("catalog-validation-doc", "CATV", 1L, baseLine("CATV")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andReturn();
        assertThat(uploadResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("validation secret");

        mockMvc.perform(get("/api/v1/documents/catalog-validation-doc")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNotFound());
    }

    @Test
    void idempotentReuploadWithCatalogFailureKeepsTheExistingVersionAnswerable() throws Exception {
        upload("alice", "retail",
                document("idempotent-catalog-doc", "CATFI", 1L, baseLine("CATFI")))
                .andExpect(status().isCreated());

        failSaves = true;
        upload("alice", "retail",
                document("idempotent-catalog-doc", "CATFI", 1L, baseLine("CATFI")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_CATALOG_UNAVAILABLE"));

        mockMvc.perform(get("/api/v1/documents/idempotent-catalog-doc")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        scriptModel(plan("CATFI"), sufficient("e1"),
                answerJson("营业厅办理 CATFI 套餐需要 30 GEL [e1]。", "e1"));
        answer("alice", "CATFI 套餐在营业厅办理多少钱？", "CATFI")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("30 GEL")));
    }

    @Test
    void newVersionCatalogFailureCannotRestoreTheReplacedOldVersion() throws Exception {
        upload("alice", "retail",
                document("new-version-catalog-doc", "CATFN", 1L, baseLine("CATFN")))
                .andExpect(status().isCreated());

        failSaves = true;
        upload("alice", "retail", document("new-version-catalog-doc", "CATFN", 2L,
                baseLine("CATFN") + "\nupgrade:升级包 45 GEL"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_CATALOG_UNAVAILABLE"));

        // The old catalog entry remains, but the old shared chunk was replaced by v2 and then
        // withdrawn by the rollback, so it cannot be answered automatically.
        mockMvc.perform(get("/api/v1/documents/new-version-catalog-doc")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        scriptModel(plan("CATFN"), unanswerable("知识库中没有该套餐的营业厅资费"));
        answer("alice", "CATFN 套餐在营业厅办理多少钱？", "CATFN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.citations").isEmpty());
    }

    private static String baseLine(String productCode) {
        return "base:营业厅办理 " + productCode + " 套餐当前资费 30 GEL";
    }

    private static List<ParsedChunk> chunks(String content) {
        List<ParsedChunk> chunks = new ArrayList<>();
        for (String line : content.lines().filter(value -> !value.isBlank()).toList()) {
            int separator = line.indexOf(':');
            String id = separator < 0 ? line : line.substring(0, separator);
            String text = separator < 0 ? line : line.substring(separator + 1);
            chunks.add(new ParsedChunk(id, "TABLE_ROW", List.of("资费"), text, "L1-L1"));
        }
        return chunks;
    }

    private Map<String, Object> document(String documentId, String productCode, long version,
                                         String content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("filename", "tariff.md");
        body.put("content", content);
        body.put("version", version);
        body.put("productCode", productCode);
        body.put("region", "GE");
        body.put("channel", "shop");
        return body;
    }

    private ResultActions upload(String userId, String knowledgeBaseId, Object body)
            throws Exception {
        return perform(post("/api/v1/knowledge-bases/{knowledgeBaseId}/documents",
                knowledgeBaseId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), userId);
    }

    private ResultActions answer(String userId, String question, String productCode)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", question);
        body.put("productCode", productCode);
        body.put("region", "GE");
        body.put("channel", "shop");
        return perform(post("/api/v1/answers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), userId);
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

    private static String unanswerable(String reason) {
        return "{\"verdict\":\"UNANSWERABLE\",\"reason\":\"" + reason + "\"}";
    }

    private static String jsonArray(String... values) {
        return Arrays.stream(values)
                .map(value -> "\"" + value + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }
}
