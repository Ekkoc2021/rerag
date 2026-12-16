package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpParserClientTest {

    private static final String BASE_URL = "http://parser.local/";

    @Test
    void postsDocumentToChunkEndpointAndMapsResponseChunks() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");

        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", "secret-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "documentId": "doc-7",
                          "filename": "manual.md",
                          "content": "  # 手册\\r\\n说明  "
                        }
                        """, true))
                .andRespond(withSuccess("""
                        {
                          "documentId": "doc-7",
                          "chunks": [
                            {
                              "chunkId": "c1",
                              "ordinal": 1,
                              "headingPath": ["手册", "办理"],
                              "chunkType": "PARAGRAPH",
                              "text": "  说明  ",
                              "sourceAnchor": "L2-L2"
                            },
                            {
                              "chunkId": "c2",
                              "ordinal": 2,
                              "headingPath": [],
                              "chunkType": "TABLE_ROW",
                              "text": "表头: 套餐; 月费\\n基础: 30 GEL",
                              "sourceAnchor": "L4-L4"
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        List<ParsedChunk> chunks = client.parse("doc-7", "manual.md", "  # 手册\r\n说明  ");

        server.verify();
        assertThat(chunks).containsExactly(
                new ParsedChunk("c1", "PARAGRAPH", List.of("手册", "办理"), "  说明  ", "L2-L2"),
                new ParsedChunk("c2", "TABLE_ROW", List.of(), "表头: 套餐; 月费\n基础: 30 GEL", "L4-L4"));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 413, 415})
    void permanentInputErrorsKeepHttpStatusAndAreNotRetryable(int status) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));

        assertThatThrownBy(() -> client.parse("doc-7", "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class)
                .hasMessageContaining(String.valueOf(status))
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_HTTP);
                    assertThat(parserException.getHttpStatus()).isEqualTo(status);
                    assertThat(parserException.isRetryable()).isFalse();
                });

        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void retryableHttpFailuresKeepHttpStatusAndAreRetryable(int status) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));

        assertThatThrownBy(() -> client.parse("doc-7", "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class)
                .hasMessageContaining(String.valueOf(status))
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_HTTP);
                    assertThat(parserException.getHttpStatus()).isEqualTo(status);
                    assertThat(parserException.isRetryable()).isTrue();
                });

        server.verify();
    }

    @Test
    void mapsConnectionFailureToRetryableUnavailableError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andRespond(withException(new IOException("connection refused")));

        assertThatThrownBy(() -> client.parse("doc-7", "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_UNAVAILABLE);
                    assertThat(parserException.getHttpStatus()).isNull();
                    assertThat(parserException.isRetryable()).isTrue();
                });

        server.verify();
    }

    @Test
    void mapsMalformedOrContractBreakingResponseToPermanentResponseError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andRespond(withSuccess("{not-json", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.parse("doc-7", "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_RESPONSE);
                    assertThat(parserException.getHttpStatus()).isNull();
                    assertThat(parserException.isRetryable()).isFalse();
                });

        server.verify();
    }

    @Test
    void rejectsResponseForAnotherDocumentOrWithoutChunks() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk"))
                .andRespond(withSuccess("""
                        {"documentId":"other-doc","chunks":[]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.parse("doc-7", "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class)
                .extracting(exception -> ((ParserClientException) exception).getCode())
                .isEqualTo(ParserClientException.ERROR_CODE_RESPONSE);

        server.verify();
    }

    @Test
    void postsPdfToChunkPdfEndpointWithStandardBase64AndMapsChunks() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        byte[] pdf = new byte[120];
        for (int i = 0; i < pdf.length; i++) {
            pdf[i] = (byte) (i * 7);
        }
        String encoded = Base64.getEncoder().encodeToString(pdf);
        assertThat(encoded).doesNotContain("\n", "\r");

        server.expect(requestTo("http://parser.local/internal/v1/chunk-pdf"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", "secret-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "documentId": "doc-7",
                          "filename": "manual.PDF",
                          "contentBase64": "%s"
                        }
                        """.formatted(encoded), true))
                .andRespond(withSuccess("""
                        {
                          "documentId": "doc-7",
                          "chunks": [
                            {
                              "chunkId": "p1-1",
                              "ordinal": 1,
                              "headingPath": ["Travel", "Hotels"],
                              "chunkType": "PARAGRAPH",
                              "text": "Q: Book?\\nA: Yes.",
                              "sourceAnchor": "p1-L3-L4"
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        List<ParsedChunk> chunks = client.parsePdf("doc-7", "manual.PDF", pdf);

        server.verify();
        assertThat(chunks).containsExactly(new ParsedChunk("p1-1", "PARAGRAPH",
                List.of("Travel", "Hotels"), "Q: Book?\nA: Yes.", "p1-L3-L4"));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 413, 415})
    void pdfPermanentInputErrorsKeepHttpStatusAndAreNotRetryable(int status) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk-pdf"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));

        assertThatThrownBy(() -> client.parsePdf("doc-7", "manual.pdf", new byte[] {1, 2, 3}))
                .isInstanceOf(ParserClientException.class)
                .hasMessageContaining(String.valueOf(status))
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_HTTP);
                    assertThat(parserException.getHttpStatus()).isEqualTo(status);
                    assertThat(parserException.isRetryable()).isFalse();
                });

        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503})
    void pdfRetryableHttpFailuresKeepHttpStatusAndAreRetryable(int status) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk-pdf"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));

        assertThatThrownBy(() -> client.parsePdf("doc-7", "manual.pdf", new byte[] {1, 2, 3}))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_HTTP);
                    assertThat(parserException.getHttpStatus()).isEqualTo(status);
                    assertThat(parserException.isRetryable()).isTrue();
                });

        server.verify();
    }

    @Test
    void pdfConnectionFailureMapsToRetryableUnavailableError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk-pdf"))
                .andRespond(withException(new IOException("connection refused")));

        assertThatThrownBy(() -> client.parsePdf("doc-7", "manual.pdf", new byte[] {1, 2, 3}))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_UNAVAILABLE);
                    assertThat(parserException.getHttpStatus()).isNull();
                    assertThat(parserException.isRetryable()).isTrue();
                });

        server.verify();
    }

    @Test
    void pdfResponseForAnotherDocumentIsRejectedAsPermanentResponseError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpParserClient(builder, BASE_URL, "secret-token");
        server.expect(requestTo("http://parser.local/internal/v1/chunk-pdf"))
                .andRespond(withSuccess("""
                        {"documentId":"other-doc","chunks":[]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.parsePdf("doc-7", "manual.pdf", new byte[] {1, 2, 3}))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_RESPONSE);
                    assertThat(parserException.getHttpStatus()).isNull();
                    assertThat(parserException.isRetryable()).isFalse();
                });

        server.verify();
    }

    @Test
    void validatesConstructorArgumentsAndTimeouts() {
        assertThatThrownBy(() -> new HttpParserClient(" ", "token"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HttpParserClient("http://parser.local", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HttpParserClient(null, "token"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new HttpParserClient("http://parser.local", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new HttpParserClient("http://parser.local", "token",
                Duration.ZERO, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HttpParserClient("http://parser.local", "token",
                Duration.ofSeconds(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
