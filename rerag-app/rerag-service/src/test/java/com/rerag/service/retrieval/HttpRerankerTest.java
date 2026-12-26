package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.common.ReragException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpRerankerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");

    private RerankServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = RerankServer.start();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void headingsHelpRankOnlyReviewedCourseContentWithoutChangingCitations() throws Exception {
        server.respondWith(request -> new RerankServer.Response(200,"{\"results\":[{\"index\":0,\"relevance_score\":0.9}]}"));
        var client = new HttpReranker(new RerankProperties(server.url(), "rerank-model", null, null, null));
        var passage = new EvidenceHit("guide:1", 1, "guide/scope#L9-L15", "body", Map.of(),
                null, null, TrustLevel.OFFICIAL);
        var req = new EvidenceQuery.Request("scope", Map.of(), Instant.EPOCH, 1);
        for (var space : List.of("course","staff")) {
            var result = client.rerank(new EvidenceQuery(req,java.util.Set.of(space)), List.of(passage));
            assertThat(result).containsExactly(passage);
        }
        assertThat(MAPPER.readTree(server.requests().getFirst().body()).at("/documents/0").asText())
                .isEqualTo("guide / scope\nbody");
        assertThat(MAPPER.readTree(server.requests().getLast().body()).at("/documents/0").asText())
                .isEqualTo("body");
    }

    @Test
    void postsConfiguredJsonAndMapsResponseIndicesToCandidates() throws Exception {
        server.respondWith(request -> new RerankServer.Response(200,
                "{\"results\":[{\"index\":2,\"relevance_score\":0.9},"
                        + "{\"index\":0,\"relevance_score\":0.5}]}"));
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", "secret-key", null, null));
        List<EvidenceHit> candidates = List.of(hit("a", "10 GEL"), hit("b", "20 GEL"),
                hit("c", "30 GEL"));

        List<EvidenceHit> result = reranker.rerank("how much?", candidates, 2);

        assertThat(result).extracting(EvidenceHit::chunkId).containsExactly("c", "a");
        assertThat(server.requests()).hasSize(1);
        RerankServer.Request request = server.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.header("content-type")).isEqualTo("application/json");
        assertThat(request.header("api-key")).isEqualTo("secret-key");
        JsonNode body = MAPPER.readTree(request.body());
        assertThat(body.path("model").asText()).isEqualTo("rerank-model");
        assertThat(body.path("query").asText()).isEqualTo("how much?");
        assertThat(body.path("documents")).hasSize(3);
        assertThat(body.path("documents").get(0).asText()).isEqualTo("10 GEL");
        assertThat(body.path("documents").get(1).asText()).isEqualTo("20 GEL");
        assertThat(body.path("documents").get(2).asText()).isEqualTo("30 GEL");
        assertThat(body.path("top_n").asInt()).isEqualTo(2);
    }

    @Test
    void capsTopNToTheNumberOfDocuments() throws Exception {
        server.respondWith(request -> new RerankServer.Response(200,
                "{\"results\":[{\"index\":0,\"relevance_score\":0.8},"
                        + "{\"index\":1,\"relevance_score\":0.4}]}"));
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));

        List<EvidenceHit> result = reranker.rerank("q",
                List.of(hit("a", "A"), hit("b", "B")), 5);

        assertThat(result).extracting(EvidenceHit::chunkId).containsExactly("a", "b");
        JsonNode body = MAPPER.readTree(server.requests().get(0).body());
        assertThat(body.path("top_n").asInt()).isEqualTo(2);
        assertThat(body.path("documents")).hasSize(2);
    }

    @Test
    void sortsByRelevanceScoreWhenResponseIsUnsortedAndHonorsLimit() {
        server.respondWith(request -> new RerankServer.Response(200,
                "{\"results\":[{\"index\":1,\"relevance_score\":0.2},"
                        + "{\"index\":2,\"relevance_score\":0.8},"
                        + "{\"index\":0,\"relevance_score\":0.5}]}"));
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));

        List<EvidenceHit> result = reranker.rerank("q",
                List.of(hit("a", "A"), hit("b", "B"), hit("c", "C")), 2);

        assertThat(result).extracting(EvidenceHit::chunkId).containsExactly("c", "a");
        assertThat(server.requests().get(0).header("api-key")).isNull();
    }

    @Test
    void preservesResponseOrderWhenScoresAreAbsent() {
        server.respondWith(request -> new RerankServer.Response(200,
                "{\"results\":[{\"index\":2},{\"index\":0}]}"));
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));

        List<EvidenceHit> result = reranker.rerank("q",
                List.of(hit("a", "A"), hit("b", "B"), hit("c", "C")), 5);

        assertThat(result).extracting(EvidenceHit::chunkId).containsExactly("c", "a");
    }

    @Test
    void emptyCandidatesReturnEmptyWithoutHttpCall() {
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));

        assertThat(reranker.rerank("q", List.of(), 3)).isEmpty();
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void non2xxResponseFailsWithTypedRerankException() {
        server.respondWith(request -> new RerankServer.Response(503, "{\"error\":\"down\"}"));
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));

        assertThatThrownBy(() -> reranker.rerank("q", List.of(hit("a", "A")), 1))
                .isInstanceOf(RerankException.class)
                .isInstanceOf(ReragException.class)
                .hasMessageContaining("HTTP 503")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(RerankException.ERROR_CODE));
    }

    @Test
    void malformedResponsesFailWithTypedRerankException() {
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));
        for (String body : new String[]{
                "not-json",
                "{}",
                "{\"results\":\"bad\"}",
                "{\"results\":[]}",
                "{\"results\":[{\"index\":3}]}",
                "{\"results\":[{\"index\":-1}]}",
                "{\"results\":[{\"index\":0},{\"index\":0}]}",
                "{\"results\":[{\"index\":\"zero\"}]}",
                "{\"results\":[{\"index\":0,\"relevance_score\":\"high\"}]}"}) {
            server.respondWith(request -> new RerankServer.Response(200, body));
            assertThatThrownBy(() -> reranker.rerank("q", List.of(hit("a", "A")), 1))
                    .as("body %s", body)
                    .isInstanceOf(RerankException.class);
        }
    }

    @Test
    void transportFailureFailsWithTypedRerankException() {
        HttpReranker reranker = new HttpReranker(new RerankProperties("http://127.0.0.1:1",
                "rerank-model", null, Duration.ofMillis(500), Duration.ofMillis(500)));

        assertThatThrownBy(() -> reranker.rerank("q", List.of(hit("a", "A")), 1))
                .isInstanceOf(RerankException.class);
    }

    @Test
    void rejectsInvalidArguments() {
        HttpReranker reranker = new HttpReranker(
                new RerankProperties(server.url(), "rerank-model", null, null, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> reranker.rerank(" ", List.of(hit("a", "A")), 1))
                .withMessageContaining("query");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> reranker.rerank("q", List.of(hit("a", "A")), 0))
                .withMessageContaining("limit");
        assertThatThrownBy(() -> reranker.rerank("q", null, 1))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new HttpReranker(null))
                .isInstanceOf(NullPointerException.class);
    }

    private static EvidenceHit hit(String id, String text) {
        return new EvidenceHit(id, 1, "catalog/A#" + id, text,
                java.util.Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, null, TrustLevel.OFFICIAL);
    }

    private static final class RerankServer implements AutoCloseable {
        record Request(String method, String path, Map<String, String> headers, String body) {
            String header(String name) {
                return headers.get(name.toLowerCase(Locale.ROOT));
            }
        }

        record Response(int status, String body) {
        }

        private final HttpServer server;
        private final List<Request> requests = new CopyOnWriteArrayList<>();
        private volatile Function<Request, Response> responder =
                request -> new Response(500, "{}");

        private RerankServer(HttpServer server) {
            this.server = server;
        }

        static RerankServer start() throws IOException {
            HttpServer server = HttpServer.create(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            RerankServer fake = new RerankServer(server);
            server.createContext("/", fake::handle);
            server.start();
            return fake;
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/rerank";
        }

        void respondWith(Function<Request, Response> responder) {
            this.responder = responder;
        }

        List<Request> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void close() {
            server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
            Map<String, String> headers = new TreeMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    headers.put(name.toLowerCase(Locale.ROOT), values.get(0));
                }
            });
            Request request = new Request(exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(), headers, body);
            requests.add(request);
            Response response = responder.apply(request);
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            } finally {
                exchange.close();
            }
        }
    }
}
