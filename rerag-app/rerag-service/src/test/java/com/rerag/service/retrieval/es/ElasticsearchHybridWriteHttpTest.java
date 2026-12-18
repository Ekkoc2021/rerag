package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.common.ReragException;
import com.rerag.service.retrieval.EmbeddingDimensionMismatchException;
import com.rerag.service.retrieval.EmbeddingException;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.ScriptedEmbeddingProvider;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticsearchHybridWriteHttpTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INDEX = "rerag-evidence";
    private static final String INDEX_PATH = "/" + INDEX;
    private static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant YESTERDAY = TODAY.minusSeconds(86400);
    private static final long STORED_SEQ_NO = 5;
    private static final long STORED_PRIMARY_TERM = 1;

    private FakeElasticsearchServer fake;

    @BeforeEach
    void setUp() throws IOException {
        fake = FakeElasticsearchServer.start();
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    @Test
    void publishVersionEmbedsAllPlannedChunksInOneBatchAndWritesVectors() throws Exception {
        var first = chunk("first", 1, "first price");
        var second = chunk("second", 1, "second price");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(Map.of(
                "first price", new float[]{1f, 2f},
                "second price", new float[]{3f, 4f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("first", "second"), Map.of(), Map.of()));
            case INDEX_PATH + "/_bulk" -> new FakeElasticsearchServer.Response(200,
                    "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"first\","
                            + "\"status\":201}},{\"index\":{\"_id\":\"second\","
                            + "\"status\":201}}]}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear(index);

        index.publishVersion(List.of(first, second));

        assertThat(embeddings.batchCalls()).containsExactly(
                List.of("first price", "second price"));
        assertThat(embeddings.singleCalls()).isEmpty();
        assertThat(fake.requests()).hasSize(2);
        String[] lines = fake.requests().get(1).body().split("\n");
        assertThat(lines).hasSize(4);
        JsonNode firstDoc = MAPPER.readTree(lines[1]);
        JsonNode secondDoc = MAPPER.readTree(lines[3]);
        assertThat(arrayValues(firstDoc.path("vector"))).containsExactly(1f, 2f);
        assertThat(arrayValues(secondDoc.path("vector"))).containsExactly(3f, 4f);
    }

    @Test
    void upsertEmbedsDocumentTextAndWritesVector() throws Exception {
        var single = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("10 GEL", new float[]{0.5f, -0.25f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of(), Map.of()));
            case INDEX_PATH + "/_doc/row" -> new FakeElasticsearchServer.Response(201,
                    "{\"result\":\"created\"}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear(index);

        assertThat(index.upsert(single)).isEqualTo(UpsertOutcome.CREATED);

        assertThat(embeddings.batchCalls()).containsExactly(List.of("10 GEL"));
        assertThat(embeddings.singleCalls()).isEmpty();
        JsonNode source = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(arrayValues(source.path("vector"))).containsExactly(0.5f, -0.25f);
    }

    @Test
    void providerAbsentOrHybridDisabledOmitsVectorAndSkipsEmbedding() throws Exception {
        var single = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("10 GEL", new float[]{0.5f, -0.25f}));

        ElasticsearchEvidenceIndex noProvider = new ElasticsearchEvidenceIndex(
                properties(true, 2), null, null);
        respondWrites(UpsertResponder.ok());
        ensureAndClear(noProvider);
        noProvider.upsert(single);
        JsonNode withoutProvider = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(withoutProvider.has("vector")).isFalse();

        fake.clearRequests();
        ElasticsearchEvidenceIndex disabled = new ElasticsearchEvidenceIndex(
                properties(false, 2), embeddings, null);
        disabled.ensureIndex();
        fake.clearRequests();
        disabled.upsert(single);
        JsonNode disabledDoc = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(disabledDoc.has("vector")).isFalse();
        assertThat(embeddings.batchCalls()).isEmpty();
        assertThat(embeddings.singleCalls()).isEmpty();
    }

    @Test
    void publishWithoutProviderOrWhenDisabledWritesNoVectorAndNeverEmbeds() throws Exception {
        var first = chunk("first", 1, "first price");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("first price", new float[]{1f, 2f}));

        ElasticsearchEvidenceIndex noProvider = new ElasticsearchEvidenceIndex(
                properties(true, 2), null, null);
        respondPublish();
        ensureAndClear(noProvider);
        noProvider.publishVersion(List.of(first));
        JsonNode noProviderDoc = MAPPER.readTree(fake.requests().get(1).body().split("\n")[1]);
        assertThat(noProviderDoc.has("vector")).isFalse();

        fake.clearRequests();
        ElasticsearchEvidenceIndex disabled = new ElasticsearchEvidenceIndex(
                properties(false, 2), embeddings, null);
        disabled.ensureIndex();
        fake.clearRequests();
        respondPublish();
        disabled.publishVersion(List.of(first));
        JsonNode disabledDoc = MAPPER.readTree(fake.requests().get(1).body().split("\n")[1]);
        assertThat(disabledDoc.has("vector")).isFalse();
        assertThat(embeddings.batchCalls()).isEmpty();
        assertThat(embeddings.singleCalls()).isEmpty();
    }

    @Test
    void dimensionMismatchOnUpsertThrowsTypedFailureBeforeAnyIndexOrDocumentRequest() {
        var single = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("10 GEL", new float[]{1f, 2f, 3f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(UpsertResponder.ok());

        assertThatThrownBy(() -> index.upsert(single))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .isInstanceOf(ReragException.class)
                .hasMessageContaining("expected 2")
                .hasMessageContaining("got 3")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(EmbeddingDimensionMismatchException.ERROR_CODE));
        assertThat(fake.requests()).isEmpty();
        assertThat(embeddings.batchCalls()).containsExactly(List.of("10 GEL"));
    }

    @Test
    void dimensionMismatchOnPublishThrowsTypedFailureBeforeAnyIndexOrDocumentRequest() {
        var first = chunk("first", 1, "first price");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("first price", new float[]{1f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondPublish();

        assertThatThrownBy(() -> index.publishVersion(List.of(first)))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);
        assertThat(fake.requests()).isEmpty();
        assertThat(embeddings.batchCalls()).containsExactly(List.of("first price"));
    }

    @Test
    void embeddingFailureOnWriteThrowsTypedEmbeddingExceptionBeforeAnyRequest() {
        var single = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.failing(
                new IllegalStateException("model down"));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(UpsertResponder.ok());

        assertThatThrownBy(() -> index.upsert(single))
                .isInstanceOf(EmbeddingException.class)
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(EmbeddingException.ERROR_CODE));
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void upsertValidatesVectorBeforeEnsuringIndexAndThenWrites() throws Exception {
        var single = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("10 GEL", new float[]{0.5f, -0.25f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(UpsertResponder.ok());

        assertThat(index.upsert(single)).isEqualTo(UpsertOutcome.CREATED);

        assertThat(fake.requests()).hasSize(3);
        assertThat(fake.requests().get(0).method()).isEqualTo("PUT");
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH);
        assertThat(fake.requests().get(1).path()).isEqualTo(INDEX_PATH + "/_mget");
        assertThat(fake.requests().get(2).path()).isEqualTo(INDEX_PATH + "/_doc/row");
        JsonNode source = MAPPER.readTree(fake.requests().get(2).body());
        assertThat(arrayValues(source.path("vector"))).containsExactly(0.5f, -0.25f);
        assertThat(embeddings.batchCalls()).containsExactly(List.of("10 GEL"));
    }

    @Test
    void withdrawNeverEmbedsAndTombstoneHasNoVector() throws Exception {
        var live = chunk("row", 2, "20 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("20 GEL", new float[]{1f, 2f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of("row", live), Map.of()));
            case INDEX_PATH + "/_doc/row" -> new FakeElasticsearchServer.Response(200,
                    "{\"result\":\"updated\"}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear(index);

        index.withdraw("row", 2);

        assertThat(embeddings.singleCalls()).isEmpty();
        assertThat(embeddings.batchCalls()).isEmpty();
        JsonNode tombstone = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(tombstone.path("withdrawn").asBoolean()).isTrue();
        assertThat(tombstone.has("vector")).isFalse();
    }

    @Test
    void unchangedUpsertStillComputesValidatedVectorThenReturnsUnchanged() {
        var existing = chunk("row", 1, "10 GEL");
        ScriptedEmbeddingProvider embeddings = ScriptedEmbeddingProvider.returning(
                Map.of("10 GEL", new float[]{1f, 2f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 2), embeddings, null);
        respondWrites(request -> request.path().equals(INDEX_PATH + "/_mget")
                ? new FakeElasticsearchServer.Response(200,
                        mgetResponse(List.of("row"), Map.of("row", existing), Map.of()))
                : new FakeElasticsearchServer.Response(404, "{}"));
        ensureAndClear(index);

        assertThat(index.upsert(existing)).isEqualTo(UpsertOutcome.UNCHANGED);
        assertThat(embeddings.batchCalls()).containsExactly(List.of("10 GEL"));
        assertThat(embeddings.singleCalls()).isEmpty();
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    private void respondPublish() {
        respondWrites(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("first"), Map.of(), Map.of()));
            case INDEX_PATH + "/_bulk" -> new FakeElasticsearchServer.Response(200,
                    "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"first\","
                            + "\"status\":201}}]}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
    }

    private void respondWrites(Function<FakeElasticsearchServer.Request,
            FakeElasticsearchServer.Response> other) {
        fake.respondWith(request -> {
            if ("PUT".equals(request.method()) && INDEX_PATH.equals(request.path())) {
                return new FakeElasticsearchServer.Response(200, "{\"acknowledged\":true}");
            }
            if ("PUT".equals(request.method()) && request.path().startsWith(INDEX_PATH + "/_doc/")) {
                return other.apply(request);
            }
            return other.apply(request);
        });
    }

    private void ensureAndClear(ElasticsearchEvidenceIndex index) {
        index.ensureIndex();
        fake.clearRequests();
    }

    private ElasticsearchProperties properties(boolean hybridEnabled, int dims) {
        return new ElasticsearchProperties(fake.url(), null, null, null, null, null, null,
                hybridEnabled, dims, 50, 100, 60, null);
    }

    private static IndexedChunk chunk(String id, long version, String text) {
        return new IndexedChunk(new EvidenceHit(id, version, "catalog/A#" + id, text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                YESTERDAY, null, TrustLevel.OFFICIAL), "retail");
    }

    private static String mgetResponse(List<String> requestedIds, Map<String, IndexedChunk> live,
                                       Map<String, Long> tombstones) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode docs = root.putArray("docs");
        Map<String, IndexedChunk> liveCopy = new LinkedHashMap<>(live);
        for (String id : requestedIds) {
            ObjectNode doc = docs.addObject();
            doc.put("_id", id);
            IndexedChunk chunk = liveCopy.remove(id);
            if (chunk != null) {
                doc.put("found", true);
                doc.put("_seq_no", STORED_SEQ_NO);
                doc.put("_primary_term", STORED_PRIMARY_TERM);
                doc.set("_source", ElasticsearchQueryBuilder.liveDocument(chunk));
            } else if (tombstones.containsKey(id)) {
                doc.put("found", true);
                doc.put("_seq_no", STORED_SEQ_NO);
                doc.put("_primary_term", STORED_PRIMARY_TERM);
                doc.set("_source",
                        ElasticsearchQueryBuilder.tombstoneDocument(id, tombstones.get(id)));
            } else {
                doc.put("found", false);
            }
        }
        liveCopy.forEach((id, chunk) -> {
            ObjectNode doc = docs.addObject();
            doc.put("_id", id);
            doc.put("found", true);
            doc.put("_seq_no", STORED_SEQ_NO);
            doc.put("_primary_term", STORED_PRIMARY_TERM);
            doc.set("_source", ElasticsearchQueryBuilder.liveDocument(chunk));
        });
        return root.toString();
    }

    private static List<Float> arrayValues(JsonNode array) {
        if (!array.isArray()) {
            throw new AssertionError("Expected JSON array but was " + array);
        }
        List<Float> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.floatValue()));
        return values;
    }

    private static final class UpsertResponder {
        static Function<FakeElasticsearchServer.Request, FakeElasticsearchServer.Response> ok() {
            return request -> switch (request.path()) {
                case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                        mgetResponse(List.of("row"), Map.of(), Map.of()));
                case INDEX_PATH + "/_doc/row" -> new FakeElasticsearchServer.Response(201,
                        "{\"result\":\"created\"}");
                default -> new FakeElasticsearchServer.Response(404, "{}");
            };
        }
    }
}
