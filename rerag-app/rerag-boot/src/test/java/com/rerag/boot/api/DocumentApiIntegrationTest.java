package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParserClientException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * HTTP contract tests for document upload, inspection and withdrawal. The parser is a stub that
 * turns each non-blank line into one content-addressed chunk; the retrieval stack is the real
 * in-memory implementation, so the end-to-end test drives a document through ingest, the catalog
 * and the answer graph. The model is mocked.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.retrieval.mode=memory",
        "rerag.document-api.enabled=true",
        "rerag.identity.users.alice=retail,other,empty-space,side-space",
        "rerag.identity.users.bob=elsewhere",
        "rerag.knowledge-spaces.spaces.retail.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.retail.required-dimensions=product,region,channel"
})
class DocumentApiIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private ParserClient parserClient;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(parserClient.parse(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> chunks(invocation.getArgument(2)));
    }

    @Test
    void uploadThenAnswerRetrievesTheSeededTariff() throws Exception {
        upload("alice", "retail", document("e2e-doc", "tariff.md",
                "base:营业厅办理 TAR 套餐当前资费 30 GEL", 1L, "TAR"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value("e2e-doc"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.chunkCount").value(1));

        scriptModel(plan("TAR"), sufficient("e1"),
                answerJson("营业厅办理 TAR 套餐需要 30 GEL [e1]。", "e1"));

        answer("alice", "TAR 套餐在营业厅办理多少钱？", "TAR")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("30 GEL")));
    }

    @Test
    void uploadRejectsInvalidExtensionWithoutCreatingACatalogEntry() throws Exception {
        upload("alice", "retail", document("invalid-ext-doc", "price.pdf",
                "base:30 GEL", 1L, "INVEXT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        document("alice", "invalid-ext-doc")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_NOT_FOUND"));
    }

    @Test
    void uploadPdfThenAnswerCitesThePdfChunkWithPageAnchor() throws Exception {
        byte[] pdf = "%PDF-1.4\nsynthetic tariff".getBytes(StandardCharsets.UTF_8);
        when(parserClient.parsePdf(eq("pdf-doc"), eq("tariff.PDF"), any(byte[].class)))
                .thenAnswer(invocation -> {
                    assertThat((byte[]) invocation.getArgument(2)).isEqualTo(pdf);
                    return List.of(new ParsedChunk("p1-anchor", "PARAGRAPH",
                            List.of("资费", "营业厅"),
                            "营业厅办理 PDFP 套餐当前资费 30 GEL", "p1-L3-L4"));
                });

        upload("alice", "retail", pdfDocument("pdf-doc", "tariff.PDF", pdf, 1L, "PDFP"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentId").value("pdf-doc"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.chunkCount").value(1));

        scriptModel(plan("PDFP"), sufficient("e1"),
                answerJson("营业厅办理 PDFP 套餐需要 30 GEL [e1]。", "e1"));

        answer("alice", "PDFP 套餐在营业厅办理多少钱？", "PDFP")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].sourceAnchor")
                        .value("资费/营业厅#p1-L3-L4"))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("30 GEL")));
    }

    @Test
    void uploadRejectsBothOrNeitherContentVariantWithoutCreatingACatalogEntry()
            throws Exception {
        byte[] pdf = "%PDF-1.4".getBytes(StandardCharsets.UTF_8);
        Map<String, Object> both = pdfDocument("both-content-doc", "tariff.pdf", pdf, 1L, "BOTH");
        both.put("content", "base:30 GEL");
        upload("alice", "retail", both)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        Map<String, Object> neitherPdf =
                pdfDocument("neither-pdf-doc", "tariff.pdf", pdf, 1L, "NEITHER");
        neitherPdf.remove("contentBase64");
        upload("alice", "retail", neitherPdf)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        Map<String, Object> neitherText = document("neither-text-doc", "tariff.md",
                "base:30 GEL", 1L, "NEITHT");
        neitherText.remove("content");
        upload("alice", "retail", neitherText)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        Map<String, Object> mdWithBase64 = document("md-b64-doc", "tariff.md",
                "base:30 GEL", 1L, "MDB64");
        mdWithBase64.remove("content");
        mdWithBase64.put("contentBase64", Base64.getEncoder().encodeToString(
                "base:30 GEL".getBytes(StandardCharsets.UTF_8)));
        upload("alice", "retail", mdWithBase64)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        document("alice", "both-content-doc").andExpect(status().isNotFound());
        document("alice", "neither-pdf-doc").andExpect(status().isNotFound());
        document("alice", "neither-text-doc").andExpect(status().isNotFound());
        document("alice", "md-b64-doc").andExpect(status().isNotFound());
    }

    @Test
    void uploadRejectsInvalidPdfBase64WithSanitized400() throws Exception {
        Map<String, Object> body = pdfDocument("invalid-b64-doc", "tariff.pdf",
                new byte[] {1, 2, 3}, 1L, "BADB64");
        body.put("contentBase64", "not*base64!!");

        MvcResult result = upload("alice", "retail", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("not*base64!!");

        document("alice", "invalid-b64-doc").andExpect(status().isNotFound());
    }

    @Test
    void uploadRejectsOversizePdfDecodedContentAndBase64StringWith413() throws Exception {
        byte[] tooLarge = new byte[2 * 1024 * 1024 + 1];
        upload("alice", "retail", pdfDocument("oversize-pdf-doc", "tariff.pdf",
                tooLarge, 1L, "OVERPDF"))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        Map<String, Object> oversizedBase64 = document("oversize-b64-doc", "tariff.pdf",
                "base:30 GEL", 1L, "OVERB64");
        oversizedBase64.remove("content");
        oversizedBase64.put("contentBase64", "A".repeat(4 * ((2 * 1024 * 1024 + 2) / 3) + 1));
        upload("alice", "retail", oversizedBase64)
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        document("alice", "oversize-pdf-doc").andExpect(status().isNotFound());
        document("alice", "oversize-b64-doc").andExpect(status().isNotFound());
    }

    @Test
    void scannedPageParserRejectionMapsToSanitized400() throws Exception {
        when(parserClient.parsePdf(anyString(), anyString(), any(byte[].class)))
                .thenThrow(new ParserClientException(ParserClientException.ERROR_CODE_HTTP,
                        "Page 2 appears scanned (74% image coverage); OCR is not supported",
                        400, false, null));

        MvcResult result = upload("alice", "retail", pdfDocument("scanned-doc", "tariff.pdf",
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8), 1L, "SCAN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("Page 2")
                .doesNotContain("OCR");

        document("alice", "scanned-doc").andExpect(status().isNotFound());
    }

    @Test
    void pdfParserRejectionsAndFailuresMapToStableStatuses() throws Exception {
        assertPdfParserFailure(401, false, 400, "RERAG_REQUEST_INVALID");
        assertPdfParserFailure(413, false, 413, "RERAG_REQUEST_INVALID");
        assertPdfParserFailure(500, true, 503, "RERAG_PARSER_UNAVAILABLE");
        assertPdfParserFailure(503, true, 503, "RERAG_PARSER_UNAVAILABLE");
        assertPdfParserFailure(null, true, 503, "RERAG_PARSER_UNAVAILABLE");
    }

    @Test
    void unsupportedPdfParserReturns503Sanitized() throws Exception {
        when(parserClient.parsePdf(anyString(), anyString(), any(byte[].class)))
                .thenThrow(new UnsupportedOperationException("parser secret"));

        MvcResult result = upload("alice", "retail", pdfDocument("unsupported-parser-doc",
                "tariff.pdf", pdfBytes("synthetic"), 1L, "UNSUP"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_PARSER_UNAVAILABLE"))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("parser secret");

        document("alice", "unsupported-parser-doc").andExpect(status().isNotFound());
    }

    @Test
    void uploadingANewPdfVersionReplacesThePreviousVersion() throws Exception {
        when(parserClient.parsePdf(anyString(), anyString(), any(byte[].class)))
                .thenAnswer(invocation -> {
                    String raw = new String((byte[]) invocation.getArgument(2),
                            StandardCharsets.UTF_8);
                    String text = raw.substring(raw.indexOf('\n') + 1);
                    return List.of(new ParsedChunk("p1-tariff", "PARAGRAPH",
                            List.of("资费"), text, "p1-L1-L1"));
                });

        upload("alice", "retail", pdfDocument("pdf-version-doc", "tariff.pdf",
                pdfBytes("营业厅办理 PDFV 套餐当前资费 30 GEL"), 1L, "PDFV"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(1));
        upload("alice", "retail", pdfDocument("pdf-version-doc", "tariff.pdf",
                pdfBytes("营业厅办理 PDFV 套餐当前资费 45 GEL"), 2L, "PDFV"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.chunkCount").value(1));

        document("alice", "pdf-version-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.chunkCount").value(1));

        scriptModel(plan("PDFV"), sufficient("e1"),
                answerJson("营业厅办理 PDFV 套餐需要 45 GEL [e1]。", "e1"));
        answer("alice", "PDFV 套餐在营业厅办理多少钱？", "PDFV")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].sourceAnchor").value("资费#p1-L1-L1"))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("45 GEL")));
    }

    @Test
    void pdfDeleteWithdrawsEvidenceAndReuploadAtSameVersionReturnsWithdrawn()
            throws Exception {
        when(parserClient.parsePdf(anyString(), anyString(), any(byte[].class)))
                .thenAnswer(invocation -> List.of(new ParsedChunk("p2-tariff", "PARAGRAPH",
                        List.of("资费"), "营业厅办理 PDFX 套餐当前资费 30 GEL", "p2-L5-L6")));

        upload("alice", "retail", pdfDocument("pdf-delete-doc", "tariff.pdf",
                pdfBytes("营业厅办理 PDFX 套餐当前资费 30 GEL"), 1L, "PDFX"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "pdf-delete-doc", 1L).andExpect(status().isNoContent());
        document("alice", "pdf-delete-doc").andExpect(status().isNotFound());
        documentVersion("alice", "pdf-delete-doc", 1L).andExpect(status().isNotFound());

        upload("alice", "retail", pdfDocument("pdf-delete-doc", "tariff.pdf",
                pdfBytes("营业厅办理 PDFX 套餐当前资费 30 GEL"), 1L, "PDFX"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_WITHDRAWN"));

        upload("alice", "retail", pdfDocument("pdf-delete-doc", "tariff.pdf",
                pdfBytes("营业厅办理 PDFX 套餐当前资费 30 GEL"), 2L, "PDFX"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2));
        document("alice", "pdf-delete-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
    }

    @Test
    void uploadRejectsWhitespaceUnpaddedAndNonCanonicalBase64() throws Exception {
        Map<String, String> variants = new LinkedHashMap<>();
        variants.put("whitespace", "JVBE\nRg==");
        variants.put("unpadded", "JVBERg");
        variants.put("noncanonical", "JVBERh==");

        for (Map.Entry<String, String> variant : variants.entrySet()) {
            String documentId = "bad-b64-" + variant.getKey() + "-doc";
            Map<String, Object> body = pdfDocument(documentId, "tariff.pdf",
                    new byte[] {1, 2, 3}, 1L, "B64BAD");
            body.put("contentBase64", variant.getValue());

            upload("alice", "retail", body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
            document("alice", documentId).andExpect(status().isNotFound());
        }
    }

    @Test
    void uploadRejectsUnsupportedDocxExtensionWith400() throws Exception {
        upload("alice", "retail", document("docx-doc", "manual.docx",
                "base:30 GEL", 1L, "DOCX"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        document("alice", "docx-doc").andExpect(status().isNotFound());
    }

    @Test
    void uploadRejectsOversizeContentWithoutCreatingACatalogEntry() throws Exception {
        String oversized = "a".repeat(2 * 1024 * 1024 + 1);

        upload("alice", "retail", document("oversize-doc", "tariff.md",
                oversized, 1L, "OVER"))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value("Document is too large"));

        document("alice", "oversize-doc").andExpect(status().isNotFound());
    }

    @Test
    void uploadRejectsMetadataMismatchAndMissingProductCode() throws Exception {
        Map<String, Object> mismatched = document("mismatch-doc", "tariff.md",
                "base:30 GEL", 1L, "MISMATCH");
        mismatched.put("knowledgeSpace", "other");
        upload("alice", "retail", mismatched)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("knowledgeSpace")));

        Map<String, Object> missingProduct = document("missing-product-doc", "tariff.md",
                "base:30 GEL", 1L, null);
        upload("alice", "retail", missingProduct)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("product")));

        document("alice", "mismatch-doc").andExpect(status().isNotFound());
        document("alice", "missing-product-doc").andExpect(status().isNotFound());
    }

    @Test
    void duplicateSameVersionAndContentIsIdempotentAndReturnsCreated() throws Exception {
        Map<String, Object> body = document("idem-doc", "tariff.md",
                "base:营业厅办理 IDEM 套餐当前资费 30 GEL", 1L, "IDEM");

        upload("alice", "retail", body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.chunkCount").value(1));
        // A repeated identical upload is idempotent in effect but keeps the 201 Created contract,
        // so a client can retry the same request without a special case.
        upload("alice", "retail", body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.chunkCount").value(1));

        MvcResult result = list("alice", "retail")
                .andExpect(status().isOk())
                .andReturn();
        String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<List<Integer>>read(response,
                "$.documents[?(@.documentId == 'idem-doc')].version")).containsExactly(1);
        assertThat(JsonPath.<List<Integer>>read(response,
                "$.documents[?(@.documentId == 'idem-doc')].chunkCount")).containsExactly(1);
    }

    @Test
    void sameVersionWithChangedContentReturns409AndKeepsThePublishedVersion() throws Exception {
        upload("alice", "retail", document("conflict-doc", "tariff.md",
                "base:30 GEL", 1L, "CONF"))
                .andExpect(status().isCreated());

        upload("alice", "retail", document("conflict-doc", "tariff.md",
                "base:40 GEL", 1L, "CONF"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_CONFLICT"));

        document("alice", "conflict-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.chunkCount").value(1));
    }

    @Test
    void staleLowerVersionReturns409() throws Exception {
        upload("alice", "retail", document("stale-doc", "tariff.md",
                "base:30 GEL", 2L, "STALE"))
                .andExpect(status().isCreated());

        upload("alice", "retail", document("stale-doc", "tariff.md",
                "base:20 GEL", 1L, "STALE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_STALE"));
    }

    @Test
    void listReturnsLatestPerDocumentAndRespectsSpaceGrants() throws Exception {
        upload("alice", "retail", document("list-retail-doc", "tariff.md",
                "base:30 GEL", 1L, "LISTR"))
                .andExpect(status().isCreated());
        upload("alice", "other", document("list-other-doc", "tariff.md",
                "base:30 GEL", 1L, "LISTO"))
                .andExpect(status().isCreated());

        list("bob", "retail")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));

        MvcResult result = list("alice", "retail")
                .andExpect(status().isOk())
                .andReturn();
        String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<List<String>>read(response, "$.documents[*].documentId"))
                .contains("list-retail-doc")
                .doesNotContain("list-other-doc");
    }

    @Test
    void unknownButGrantedSpaceReturnsAnEmptyList() throws Exception {
        list("alice", "empty-space")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documents", hasSize(0)));

        list("bob", "empty-space")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }

    @Test
    void detailReturnsMetadataAndSupportsLatestAndExplicitVersion() throws Exception {
        upload("alice", "retail", document("detail-doc", "tariff.md",
                "base:30 GEL", 1L, "DETAIL"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("detail-doc", "tariff.md",
                "base:30 GEL\nupgrade:45 GEL", 2L, "DETAIL"))
                .andExpect(status().isCreated());

        document("alice", "detail-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentId").value("detail-doc"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.knowledgeSpace").value("retail"))
                .andExpect(jsonPath("$.trustLevel").value("OFFICIAL"))
                .andExpect(jsonPath("$.dimensions.product").value("DETAIL"))
                .andExpect(jsonPath("$.dimensions.region").value("GE"))
                .andExpect(jsonPath("$.dimensions.channel").value("shop"))
                .andExpect(jsonPath("$.productCode").doesNotExist())
                .andExpect(jsonPath("$.region").doesNotExist())
                .andExpect(jsonPath("$.channel").doesNotExist())
                .andExpect(jsonPath("$.chunkCount").value(2))
                .andExpect(jsonPath("$.updatedAt").exists());

        documentVersion("alice", "detail-doc", 1L)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.chunkCount").value(1));

        documentVersion("alice", "detail-doc", 9L).andExpect(status().isNotFound());
    }

    @Test
    void deleteWithdrawsTheVersionAndTheAnswerFallsBackToNoEvidence() throws Exception {
        upload("alice", "other", document("delete-doc", "tariff.md",
                "base:营业厅办理 DEL 套餐当前资费 30 GEL", 1L, "DEL"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "delete-doc", 1L)
                .andExpect(status().isNoContent());

        document("alice", "delete-doc").andExpect(status().isNotFound());
        deleteDocument("alice", "delete-doc", 1L).andExpect(status().isNotFound());

        scriptModel(plan("DEL"), unanswerable("知识库中没有该套餐的营业厅资费"));
        answer("alice", "DEL 套餐在营业厅办理多少钱？", "DEL")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.citations").isEmpty());
    }

    @Test
    void unknownAndUngrantedDocumentsAreNotFoundWithoutLeakingExistence() throws Exception {
        upload("alice", "other", document("private-doc", "tariff.md",
                "base:30 GEL", 1L, "PRIV"))
                .andExpect(status().isCreated());

        document("alice", "never-exists")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_NOT_FOUND"));
        document("bob", "private-doc")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_NOT_FOUND"));
        deleteDocument("bob", "private-doc", 1L).andExpect(status().isNotFound());
        // Bob's rejected delete must not have withdrawn Alice's document.
        document("alice", "private-doc").andExpect(status().isOk());
    }

    @Test
    void uploadToAnUngrantedSpaceIsForbiddenAndNothingIsStored() throws Exception {
        upload("bob", "retail", document("bob-doc", "tariff.md",
                "base:30 GEL", 1L, "BOBDENY"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));

        document("alice", "bob-doc").andExpect(status().isNotFound());
    }

    @Test
    void parserUnavailableReturns503WithoutCreatingACatalogEntry() throws Exception {
        when(parserClient.parse(anyString(), anyString(), anyString()))
                .thenThrow(new ParserClientException(
                        ParserClientException.ERROR_CODE_UNAVAILABLE, "down"));

        upload("alice", "retail", document("parser-doc", "tariff.md",
                "base:30 GEL", 1L, "PARSER"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RERAG_PARSER_UNAVAILABLE"));

        document("alice", "parser-doc").andExpect(status().isNotFound());
    }

    @Test
    void missingIdentityIsForbiddenOnEveryEndpoint() throws Exception {
        upload(null, "retail", document("no-user-doc", "tariff.md",
                "base:30 GEL", 1L, "NOUSER"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
        list(null, "retail").andExpect(status().isForbidden());
        document(null, "no-user-doc").andExpect(status().isForbidden());
        deleteDocument(null, "no-user-doc", 1L).andExpect(status().isForbidden());
    }

    @Test
    void uploadAcceptsExplicitValidityWindowAndExperienceTrust() throws Exception {
        Map<String, Object> body = document("window-doc", "tariff.md",
                "base:30 GEL", 1L, "WINDOW");
        body.put("validFrom", "2026-01-01T00:00:00Z");
        body.put("validUntil", "2026-07-01T00:00:00Z");
        body.put("trustLevel", "EXPERIENCE");

        upload("alice", "retail", body).andExpect(status().isCreated());

        document("alice", "window-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trustLevel").value("EXPERIENCE"))
                .andExpect(jsonPath("$.validFrom").value("2026-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.validUntil").value("2026-07-01T00:00:00Z"));
    }

    @Test
    void uploadRejectsInvalidVersionValidityWindowAndTrustLevel() throws Exception {
        upload("alice", "retail", document("invalid-version-doc", "tariff.md",
                "base:30 GEL", 0L, "VALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
        upload("alice", "retail", document("missing-version-doc", "tariff.md",
                "base:30 GEL", null, "VALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        Map<String, Object> badWindow = document("bad-window-doc", "tariff.md",
                "base:30 GEL", 1L, "VALID");
        badWindow.put("validFrom", "2026-02-01T00:00:00Z");
        badWindow.put("validUntil", "2026-01-01T00:00:00Z");
        upload("alice", "retail", badWindow)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("validUntil")));

        Map<String, Object> badTrust = document("bad-trust-doc", "tariff.md",
                "base:30 GEL", 1L, "VALID");
        badTrust.put("trustLevel", "GOLD");
        upload("alice", "retail", badTrust)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("trustLevel")));

        Map<String, Object> badDate = document("bad-date-doc", "tariff.md",
                "base:30 GEL", 1L, "VALID");
        badDate.put("validFrom", "not-a-date");
        upload("alice", "retail", badDate)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"))
                .andExpect(jsonPath("$.message").value(containsString("validFrom")));

        document("alice", "invalid-version-doc").andExpect(status().isNotFound());
        document("alice", "missing-version-doc").andExpect(status().isNotFound());
        document("alice", "bad-window-doc").andExpect(status().isNotFound());
        document("alice", "bad-trust-doc").andExpect(status().isNotFound());
        document("alice", "bad-date-doc").andExpect(status().isNotFound());
    }

    @Test
    void deletingTheLatestVersionIsRejectedWhenEarlierVersionsExist() throws Exception {
        upload("alice", "retail", document("versioned-doc", "tariff.md",
                "base:营业厅办理 VERS 套餐当前资费 30 GEL", 1L, "VERS"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("versioned-doc", "tariff.md",
                "base:营业厅办理 VERS 套餐当前资费 30 GEL", 2L, "VERS"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "versioned-doc", 2L)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_HAS_EARLIER_VERSIONS"));

        document("alice", "versioned-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.chunkCount").value(1));
        documentVersion("alice", "versioned-doc", 1L)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunkCount").value(1));

        scriptModel(plan("VERS"), sufficient("e1"),
                answerJson("营业厅办理 VERS 套餐需要 30 GEL [e1]。", "e1"));
        answer("alice", "VERS 套餐在营业厅办理多少钱？", "VERS")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].text").value(containsString("30 GEL")));
    }

    @Test
    void deletingANonLatestVersionKeepsTheLatestVersionAnswerable() throws Exception {
        upload("alice", "retail", document("nonlatest-doc", "tariff.md",
                "base:营业厅办理 NONLAT 套餐当前资费 30 GEL", 1L, "NONLAT"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("nonlatest-doc", "tariff.md",
                "base:营业厅办理 NONLAT 套餐当前资费 30 GEL", 2L, "NONLAT"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "nonlatest-doc", 1L).andExpect(status().isNoContent());

        documentVersion("alice", "nonlatest-doc", 1L).andExpect(status().isNotFound());
        document("alice", "nonlatest-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));

        scriptModel(plan("NONLAT"), sufficient("e1"),
                answerJson("营业厅办理 NONLAT 套餐需要 30 GEL [e1]。", "e1"));
        answer("alice", "NONLAT 套餐在营业厅办理多少钱？", "NONLAT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"));
    }

    @Test
    void deletingTheWholeDocumentWithdrawsEveryVersionAndAllEvidence() throws Exception {
        upload("alice", "retail", document("whole-doc", "tariff.md",
                "base:营业厅办理 WHOLEDEL 套餐当前资费 30 GEL", 1L, "WHOLEDEL"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("whole-doc", "tariff.md",
                "base:营业厅办理 WHOLEDEL 套餐当前资费 30 GEL\nupgrade:升级包 45 GEL", 2L,
                "WHOLEDEL"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "whole-doc", null).andExpect(status().isNoContent());

        document("alice", "whole-doc").andExpect(status().isNotFound());
        documentVersion("alice", "whole-doc", 1L).andExpect(status().isNotFound());

        MvcResult listResult = list("alice", "retail")
                .andExpect(status().isOk())
                .andReturn();
        String listBody = listResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<List<String>>read(listBody, "$.documents[*].documentId"))
                .doesNotContain("whole-doc");

        scriptModel(plan("WHOLEDEL"), unanswerable("知识库中没有该套餐的营业厅资费"));
        answer("alice", "WHOLEDEL 套餐在营业厅办理多少钱？", "WHOLEDEL")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REFUSED"))
                .andExpect(jsonPath("$.refusalReason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.citations").isEmpty());
    }

    @Test
    void reuploadingAWithdrawnVersionRequiresAHigherVersion() throws Exception {
        upload("alice", "retail", document("withdrawn-doc", "tariff.md",
                "base:30 GEL", 1L, "WITHD"))
                .andExpect(status().isCreated());
        deleteDocument("alice", "withdrawn-doc", 1L).andExpect(status().isNoContent());

        upload("alice", "retail", document("withdrawn-doc", "tariff.md",
                "base:30 GEL", 1L, "WITHD"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_WITHDRAWN"));

        upload("alice", "retail", document("withdrawn-doc", "tariff.md",
                "base:30 GEL", 2L, "WITHD"))
                .andExpect(status().isCreated());
        document("alice", "withdrawn-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
    }

    @Test
    void replayingAnOlderWithdrawnVersionReturnsTheWithdrawnCode() throws Exception {
        upload("alice", "retail", document("older-withdrawn-doc", "tariff.md",
                "base:30 GEL", 1L, "WITHOLD"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("older-withdrawn-doc", "tariff.md",
                "base:30 GEL", 2L, "WITHOLD"))
                .andExpect(status().isCreated());

        deleteDocument("alice", "older-withdrawn-doc", 1L).andExpect(status().isNoContent());

        // v1 was withdrawn even though v2 is still latest; the withdrawn check must run before the
        // stale check so the caller gets the actionable code.
        upload("alice", "retail", document("older-withdrawn-doc", "tariff.md",
                "base:30 GEL", 1L, "WITHOLD"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_WITHDRAWN"));
    }

    @Test
    void whitespaceOnlyDifferenceAtTheSameVersionReturns409() throws Exception {
        when(parserClient.parse(eq("blank-doc"), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String content = invocation.getArgument(2);
                    String text = content.substring(content.indexOf(':') + 1);
                    return List.of(new ParsedChunk("base", "TABLE_ROW", List.of("资费"), text,
                            "L1-L1"));
                });

        upload("alice", "retail", document("blank-doc", "tariff.md",
                "base:30 GEL", 1L, "BLANK"))
                .andExpect(status().isCreated());
        upload("alice", "retail", document("blank-doc", "tariff.md",
                "base:30 GEL ", 1L, "BLANK"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_CONFLICT"));

        document("alice", "blank-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunkCount").value(1));
    }

    @Test
    void metadataOnlyChangeAtTheSameVersionReturns409() throws Exception {
        upload("alice", "retail", document("meta-doc", "tariff.md",
                "base:30 GEL", 1L, "META"))
                .andExpect(status().isCreated());

        Map<String, Object> changedRegion = document("meta-doc", "tariff.md",
                "base:30 GEL", 1L, "META");
        changedRegion.put("dimensions",
                Map.of("product", "META", "region", "US", "channel", "shop"));
        upload("alice", "retail", changedRegion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_INGEST_VERSION_CONFLICT"));

        document("alice", "meta-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dimensions.region").value("GE"));
    }

    @Test
    void sameDocumentIdCannotMoveToAnotherKnowledgeSpace() throws Exception {
        upload("alice", "retail", document("space-doc", "tariff.md",
                "base:30 GEL", 1L, "SPACE"))
                .andExpect(status().isCreated());

        upload("alice", "side-space", document("space-doc", "tariff.md",
                "base:30 GEL", 1L, "SPACE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RERAG_DOCUMENT_SPACE_CONFLICT"))
                .andExpect(jsonPath("$.message").value(not(containsString("retail"))))
                .andExpect(jsonPath("$.message").value(not(containsString("side-space"))));

        document("alice", "space-doc")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.knowledgeSpace").value("retail"));
    }

    @Test
    void uploadRejectsNulCharactersInInputFieldsAndParserChunkIdsWith400() throws Exception {
        upload("alice", "retail", document("nul\u0000doc", "tariff.md", "base:30 GEL", 1L,
                "NUL"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
        for (String field : List.of("product", "region", "channel")) {
            Map<String, Object> body = document("nul-field-" + field, "tariff.md",
                    "base:30 GEL", 1L, "NUL");
            @SuppressWarnings("unchecked")
            Map<String, Object> dimensions =
                    new LinkedHashMap<>((Map<String, Object>) body.get("dimensions"));
            dimensions.put(field, String.valueOf(dimensions.get(field)) + "\u0000");
            body.put("dimensions", dimensions);
            upload("alice", "retail", body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
        }
        upload("alice", "retail", document("nul-content-doc", "tariff.md",
                "base:30 GEL\u0000", 1L, "NUL"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));

        when(parserClient.parse(eq("nul-chunk-doc"), anyString(), anyString()))
                .thenReturn(List.of(new ParsedChunk("bad\u0000id", "PARAGRAPH",
                        List.of("资费"), "text", "L1")));
        upload("alice", "retail", document("nul-chunk-doc", "tariff.md", "base:30 GEL", 1L,
                "NULC"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RERAG_REQUEST_INVALID"));
        document("alice", "nul-chunk-doc").andExpect(status().isNotFound());
    }

    @Test
    void parserClientRejectionsMapToSafeClientErrors() throws Exception {
        assertParserFailure(415, false, 400, "RERAG_REQUEST_INVALID");
        assertParserFailure(400, false, 400, "RERAG_REQUEST_INVALID");
        assertParserFailure(401, false, 400, "RERAG_REQUEST_INVALID");
        assertParserFailure(413, false, 413, "RERAG_REQUEST_INVALID");
    }

    @Test
    void parserServerAndConnectionFailuresMapTo503() throws Exception {
        assertParserFailure(500, false, 503, "RERAG_PARSER_UNAVAILABLE");
        assertParserFailure(429, true, 503, "RERAG_PARSER_UNAVAILABLE");
        assertParserFailure(null, true, 503, "RERAG_PARSER_UNAVAILABLE");
        assertParserFailure(null, false, 503, "RERAG_PARSER_UNAVAILABLE");
    }

    private void assertParserFailure(Integer httpStatus, boolean retryable, int expectedStatus,
                                     String expectedCode) throws Exception {
        String suffix = String.valueOf(httpStatus) + "-" + retryable;
        doThrow(new ParserClientException(ParserClientException.ERROR_CODE_HTTP,
                "parser secret", httpStatus, retryable, null))
                .when(parserClient).parse(anyString(), anyString(), anyString());

        MvcResult result = upload("alice", "retail",
                document("parser-" + suffix + "-doc", "tariff.md", "base:30 GEL", 1L, "PARSE"))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("parser secret");
    }

    private void assertPdfParserFailure(Integer httpStatus, boolean retryable,
                                        int expectedStatus, String expectedCode) throws Exception {
        String suffix = String.valueOf(httpStatus) + "-" + retryable;
        ParserClientException failure = httpStatus == null
                ? new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE,
                        "parser secret", null, true, new RuntimeException("connection refused"))
                : new ParserClientException(ParserClientException.ERROR_CODE_HTTP,
                        "parser secret", httpStatus, retryable, null);
        doThrow(failure).when(parserClient).parsePdf(anyString(), anyString(),
                any(byte[].class));

        MvcResult result = upload("alice", "retail",
                pdfDocument("pdf-parser-" + suffix + "-doc", "tariff.pdf", pdfBytes("x"),
                        1L, "PPARSE"))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("parser secret");
    }

    private static byte[] pdfBytes(String marker) {
        return ("%PDF-1.4\n" + marker).getBytes(StandardCharsets.UTF_8);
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

    private Map<String, Object> document(String documentId, String filename, String content,
                                         Long version, String productCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("filename", filename);
        body.put("content", content);
        if (version != null) {
            body.put("version", version);
        }
        body.put("dimensions", dimensions(productCode));
        return body;
    }

    private Map<String, Object> pdfDocument(String documentId, String filename, byte[] pdf,
                                            Long version, String productCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("filename", filename);
        body.put("contentBase64", Base64.getEncoder().encodeToString(pdf));
        if (version != null) {
            body.put("version", version);
        }
        body.put("dimensions", dimensions(productCode));
        return body;
    }

    private static Map<String, Object> dimensions(String productCode) {
        Map<String, Object> dimensions = new LinkedHashMap<>();
        if (productCode != null) {
            dimensions.put("product", productCode);
        }
        dimensions.put("region", "GE");
        dimensions.put("channel", "shop");
        return dimensions;
    }

    private ResultActions upload(String userId, String knowledgeBaseId, Object body)
            throws Exception {
        return perform(post("/api/v1/knowledge-bases/{knowledgeBaseId}/documents",
                knowledgeBaseId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), userId);
    }

    private ResultActions list(String userId, String knowledgeBaseId) throws Exception {
        return perform(get("/api/v1/knowledge-bases/{knowledgeBaseId}/documents",
                knowledgeBaseId), userId);
    }

    private ResultActions document(String userId, String documentId) throws Exception {
        return perform(get("/api/v1/documents/{documentId}", documentId), userId);
    }

    private ResultActions documentVersion(String userId, String documentId, long version)
            throws Exception {
        return perform(get("/api/v1/documents/{documentId}", documentId)
                .queryParam("version", Long.toString(version)), userId);
    }

    private ResultActions deleteDocument(String userId, String documentId, Long version)
            throws Exception {
        MockHttpServletRequestBuilder request = delete("/api/v1/documents/{documentId}",
                documentId);
        if (version != null) {
            request.queryParam("version", Long.toString(version));
        }
        return perform(request, userId);
    }

    private ResultActions answer(String userId, String question, String productCode)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", question);
        body.put("dimensions", dimensions(productCode));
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
