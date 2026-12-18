package com.rerag.service.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HttpWikiSourceTest {

    private static final Instant SINCE = Instant.parse("2026-01-02T03:04:05.123Z");
    private static final String ENCODED_SINCE = "2026-01-02T03%3A04%3A05.123Z";
    private static final String SECRET = "secret-wiki-token";

    private FakeWikiServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = FakeWikiServer.start();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void sendsDefaultAuthorizationHeaderAndEncodedSinceAndParsesPages() {
        server.respond(200, """
                [
                  {
                    "id": " page-1 ",
                    "title": " A plan ",
                    "content": "# A plan\\nmonthly 30 GEL",
                    "updatedAt": "2026-01-02T03:04:05.123Z",
                    "deleted": false,
                    "space": "retail",
                    "dimensions": {"product": "A", "region": "GE", "channel": "shop"},
                    "validFrom": "2026-01-01T00:00:00Z",
                    "validUntil": "2027-01-01T00:00:00Z",
                    "trustLevel": "EXPERIENCE"
                  },
                  {
                    "id": "gone",
                    "updatedAt": "2026-01-03T00:00:00Z",
                    "deleted": true
                  }
                ]
                """);
        HttpWikiSource source = new HttpWikiSource(properties(server.url(), null, null, null));

        List<WikiPage> pages = source.fetchUpdatedSince(SINCE, true);

        assertThat(server.requests()).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/api/pages");
            assertThat(request.query()).isEqualTo(
                    "updatedSince=" + ENCODED_SINCE + "&includeDeleted=true");
            assertThat(request.header("Authorization")).isEqualTo("Bearer " + SECRET);
            assertThat(request.header("Accept")).isEqualTo("application/json");
        });
        assertThat(pages).hasSize(2);
        assertThat(pages.get(0)).isEqualTo(new WikiPage(
                "page-1", "A plan", "# A plan\nmonthly 30 GEL",
                Instant.parse("2026-01-02T03:04:05.123Z"), false,
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2027-01-01T00:00:00Z"), TrustLevel.EXPERIENCE));
        assertThat(pages.get(1)).isEqualTo(new WikiPage(
                "gone", "", null, Instant.parse("2026-01-03T00:00:00Z"), true,
                null, null, null, null, null));
        assertThat(source.toString()).doesNotContain(SECRET);
    }

    @Test
    void supportsCustomHeaderRawTokenAndListPathPlaceholders() {
        server.respond(200, "[]");
        WikiProperties properties = new WikiProperties(
                server.url() + "/", SECRET, "X-Wiki-Token", "",
                "/v2/docs?since={since}&deleted={includeDeleted}&limit=50",
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, "docs", null, null, false);
        HttpWikiSource source = new HttpWikiSource(properties);

        assertThat(source.fetchUpdatedSince(SINCE, false)).isEmpty();

        assertThat(server.requests()).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo("/v2/docs");
            assertThat(request.query()).isEqualTo(
                    "since=" + ENCODED_SINCE + "&deleted=false&limit=50");
            assertThat(request.header("X-Wiki-Token")).isEqualTo(SECRET);
            assertThat(request.header("Authorization")).isNull();
        });
    }

    @Test
    void includeDeletedFalseOverridesDefaultTemplateFlag() {
        server.respond(200, "[]");
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));

        source.fetchUpdatedSince(SINCE, false);

        assertThat(server.requests()).singleElement()
                .extracting(FakeWikiServer.Request::query)
                .isEqualTo("updatedSince=" + ENCODED_SINCE + "&includeDeleted=false");
    }

    @Test
    void includeDeletedTrueOverridesLiteralFalseTemplateFlagSymmetrically() {
        server.respond(200, "[]");
        WikiProperties properties = new WikiProperties(
                server.url(), SECRET, null, null,
                "/api/pages?updatedSince={since}&includeDeleted=false",
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, null, null, false);
        HttpWikiSource source = new HttpWikiSource(properties);

        source.fetchUpdatedSince(SINCE, true);

        assertThat(server.requests()).singleElement()
                .extracting(FakeWikiServer.Request::query)
                .isEqualTo("updatedSince=" + ENCODED_SINCE + "&includeDeleted=true");
    }

    @Test
    void duplicatePageIdsAreRejectedAsResponseErrors() {
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));
        String[] duplicateBodies = {
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\"},"
                        + "{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:05:00Z\"}]",
                "[{\"id\":\" page-1 \",\"updatedAt\":\"2026-01-02T03:04:05Z\"},"
                        + "{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:05:00Z\"}]"
        };
        for (String body : duplicateBodies) {
            server.respond(200, body);
            assertThatThrownBy(() -> source.fetchUpdatedSince(SINCE, true))
                    .isInstanceOf(WikiSyncException.class)
                    .satisfies(exception -> {
                        WikiSyncException failure = (WikiSyncException) exception;
                        assertThat(failure.getCode())
                                .isEqualTo(WikiSyncException.ERROR_CODE_RESPONSE);
                        assertThat(failure.getMessage()).contains("duplicate");
                        assertThat(describe(exception)).doesNotContain(SECRET);
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 404})
    void permanentHttpErrorsAreTypedAndNotRetryable(int status) {
        server.respond(status, "failed for " + SECRET);
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));

        assertThatThrownBy(() -> source.fetchUpdatedSince(SINCE, true))
                .isInstanceOf(WikiSyncException.class)
                .hasMessageContaining(String.valueOf(status))
                .satisfies(exception -> {
                    WikiSyncException failure = (WikiSyncException) exception;
                    assertThat(failure.getCode()).isEqualTo(WikiSyncException.ERROR_CODE_HTTP);
                    assertThat(failure.getHttpStatus()).isEqualTo(status);
                    assertThat(failure.getStatusCode()).isEqualTo(status);
                    assertThat(failure.isRetryable()).isFalse();
                    assertThat(describe(exception)).doesNotContain(SECRET);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 503})
    void retryableHttpErrorsAreTypedAndRetryable(int status) {
        server.respond(status, "failed for " + SECRET);
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));

        assertThatThrownBy(() -> source.fetchUpdatedSince(SINCE, true))
                .isInstanceOf(WikiSyncException.class)
                .satisfies(exception -> {
                    WikiSyncException failure = (WikiSyncException) exception;
                    assertThat(failure.getCode()).isEqualTo(WikiSyncException.ERROR_CODE_HTTP);
                    assertThat(failure.getHttpStatus()).isEqualTo(status);
                    assertThat(failure.isRetryable()).isTrue();
                    assertThat(describe(exception)).doesNotContain(SECRET);
                });
    }

    @Test
    void mapsMalformedJsonAndContractViolationsToResponseErrors() {
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));
        String[] malformedBodies = {
                "not json " + SECRET,
                "{\"pages\":[]}",
                "[null]",
                "[{\"updatedAt\":\"2026-01-02T03:04:05Z\"}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"not-a-time\"}]",
                "[{\"id\":\"bad id\",\"updatedAt\":\"2026-01-02T03:04:05Z\"}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\","
                        + "\"trustLevel\":\"GOLD\"}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\","
                        + "\"deleted\":\"yes\"}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\","
                        + "\"content\":123}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\","
                        + "\"dimensions\":\"not-an-object\"}]",
                "[{\"id\":\"page-1\",\"updatedAt\":\"2026-01-02T03:04:05Z\","
                        + "\"dimensions\":{\"product\":123}}]"
        };
        for (String body : malformedBodies) {
            server.respond(200, body);
            assertThatThrownBy(() -> source.fetchUpdatedSince(SINCE, true))
                    .isInstanceOf(WikiSyncException.class)
                    .satisfies(exception -> {
                        WikiSyncException failure = (WikiSyncException) exception;
                        assertThat(failure.getCode())
                                .isEqualTo(WikiSyncException.ERROR_CODE_RESPONSE);
                        assertThat(failure.getHttpStatus()).isNull();
                        assertThat(failure.isRetryable()).isFalse();
                        assertThat(describe(exception)).doesNotContain(SECRET);
                    });
        }
    }

    @Test
    void mapsConnectionFailureToRetryableUnavailableError() throws IOException {
        FakeWikiServer closed = FakeWikiServer.start();
        String url = closed.url();
        closed.close();
        HttpWikiSource source = new HttpWikiSource(properties(url, null, null, null));

        assertThatThrownBy(() -> source.fetchUpdatedSince(SINCE, true))
                .isInstanceOf(WikiSyncException.class)
                .satisfies(exception -> {
                    WikiSyncException failure = (WikiSyncException) exception;
                    assertThat(failure.getCode())
                            .isEqualTo(WikiSyncException.ERROR_CODE_UNAVAILABLE);
                    assertThat(failure.getHttpStatus()).isNull();
                    assertThat(failure.isRetryable()).isTrue();
                    assertThat(describe(exception)).doesNotContain(SECRET);
                });
    }

    @Test
    void rejectsNullSince() {
        HttpWikiSource source = new HttpWikiSource(
                properties(server.url(), null, null, null));

        assertThatThrownBy(() -> source.fetchUpdatedSince(null, true))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("since");
    }

    private static WikiProperties properties(String baseUrl, String tokenHeader,
                                             String tokenPrefix, String listPath) {
        return new WikiProperties(baseUrl, SECRET, tokenHeader, tokenPrefix, listPath,
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, null, null, false);
    }

    private static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder(String.valueOf(failure));
        Throwable cause = failure.getCause();
        while (cause != null) {
            text.append(' ').append(cause);
            cause = cause.getCause();
        }
        return text.toString();
    }

    /** Loopback-only fake wiki endpoint that records raw requests and returns canned responses. */
    private static final class FakeWikiServer implements AutoCloseable {

        record Request(String method, String path, String query, Map<String, String> headers) {
            String header(String name) {
                return headers.get(name.toLowerCase(Locale.ROOT));
            }
        }

        private final HttpServer server;
        private final List<Request> requests = new CopyOnWriteArrayList<>();
        private volatile int status = 200;
        private volatile String body = "[]";

        private FakeWikiServer(HttpServer server) {
            this.server = server;
        }

        static FakeWikiServer start() throws IOException {
            HttpServer server = HttpServer.create(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            FakeWikiServer fake = new FakeWikiServer(server);
            server.createContext("/", fake::handle);
            server.start();
            return fake;
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void respond(int status, String body) {
            this.status = status;
            this.body = body;
        }

        List<Request> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void close() {
            server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            Map<String, String> headers = new TreeMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    headers.put(name.toLowerCase(Locale.ROOT), values.get(0));
                }
            });
            requests.add(new Request(exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(),
                    exchange.getRequestURI().getRawQuery(), headers));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            } finally {
                exchange.close();
            }
        }
    }
}
