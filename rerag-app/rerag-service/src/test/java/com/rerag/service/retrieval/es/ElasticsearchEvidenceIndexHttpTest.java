package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.common.ReragException;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticsearchEvidenceIndexHttpTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INDEX = "rerag-evidence";
    private static final String INDEX_PATH = "/" + INDEX;
    private static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant YESTERDAY = TODAY.minusSeconds(86400);
    private static final Instant TOMORROW = TODAY.plusSeconds(86400);
    private static final Set<String> RETAIL = Set.of("retail");
    private static final long STORED_SEQ_NO = 5;
    private static final long STORED_PRIMARY_TERM = 1;
    private static final String VERSION_CONFLICT_BODY =
            "{\"error\":{\"type\":\"version_conflict_engine_exception\","
                    + "\"root_cause\":[{\"type\":\"version_conflict_engine_exception\"}]},"
                    + "\"status\":409}";

    private FakeElasticsearchServer fake;
    private ElasticsearchEvidenceIndex index;

    @BeforeEach
    void setUp() throws IOException {
        fake = FakeElasticsearchServer.start();
        index = new ElasticsearchEvidenceIndex(properties(fake.url()));
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    @Test
    void exactLookupRequiresCompleteScopedResults() throws Exception {
        var row = chunk("a", 1, "retail", "A", "GE", "shop", "A | 维护团队 | 甲方组");
        var response = (ObjectNode) MAPPER.readTree(searchResponse(List.of(row)));
        response.put("timed_out", false);
        var shards = response.putObject("_shards").put("failed", 0);
        var count = ((ObjectNode) response.get("hits")).putObject("total").put("relation", "eq").put("value", 1);
        respond(request -> new FakeElasticsearchServer.Response(200, response.toString()));
        ensureAndClear();
        var query = query(RETAIL, TODAY, 5);
        assertThat(index.smallScope(query)).containsExactly(row.hit());
        var body = MAPPER.readTree(fake.requests().getFirst().body());
        assertThat(body.path("size").asInt()).isEqualTo(65);
        assertThat(body.at("/query/bool/filter")).isEqualTo(
                ElasticsearchQueryBuilder.searchRequest(query).orElseThrow().at("/query/bool/filter"));
        response.put("timed_out", true);
        assertThat(index.smallScope(query)).isEmpty();
        response.put("timed_out", false);
        shards.put("failed", 1);
        assertThat(index.smallScope(query)).isEmpty();
        shards.put("failed", 0);
        count.put("relation", "gte");
        assertThat(index.smallScope(query)).isEmpty();
        count.put("relation", "eq").put("value", 2);
        assertThat(index.smallScope(query)).isEmpty();
        count.put("value", 65);
        assertThat(index.smallScope(query)).isEmpty();
        assertThat(index.smallScope(query(Set.of("care", "retail"), TODAY, 5))).isEmpty();
    }

    @Test
    void ensureIndexPutsMappingIdempotently() throws Exception {
        fake.respondWith(request -> new FakeElasticsearchServer.Response(200,
                "{\"acknowledged\":true}"));

        index.ensureIndex();
        index.ensureIndex();

        assertThat(fake.requests()).hasSize(1);
        var request = fake.requests().get(0);
        assertThat(request.method()).isEqualTo("PUT");
        assertThat(request.path()).isEqualTo(INDEX_PATH);
        assertThat(request.header("content-type")).isEqualTo("application/json");
        JsonNode properties = MAPPER.readTree(request.body())
                .path("mappings").path("properties");
        assertThat(properties.path("chunkId").path("type").asText()).isEqualTo("keyword");
        assertThat(properties.path("documentVersion").path("type").asText()).isEqualTo("long");
        assertThat(properties.path("validFrom").path("type").asText()).isEqualTo("date_nanos");
        assertThat(properties.path("validFrom").path("format").asText())
                .isEqualTo("strict_date_optional_time_nanos");
        assertThat(properties.path("withdrawn").path("type").asText()).isEqualTo("boolean");
    }

    @Test
    void ensureIndexUsesParsedErrorTypesForResourceAlreadyExists() {
        fake.respondWith(request -> new FakeElasticsearchServer.Response(400,
                "{\"error\":{\"type\":\"resource_already_exists_exception\"},\"status\":400}"));
        index.ensureIndex();
        index.ensureIndex();
        assertThat(fake.requests()).hasSize(1);

        fake.clearRequests();
        fake.respondWith(request -> new FakeElasticsearchServer.Response(400,
                "{\"error\":{\"type\":\"illegal_argument_exception\",\"root_cause\":["
                        + "{\"type\":\"resource_already_exists_exception\"}]},\"status\":400}"));
        new ElasticsearchEvidenceIndex(properties(fake.url())).ensureIndex();
        assertThat(fake.requests()).hasSize(1);

        for (String body : new String[]{
                "{\"error\":{\"type\":\"illegal_argument_exception\","
                        + "\"reason\":\"contains resource_already_exists text\"},\"status\":400}",
                "{\"message\":\"resource_already_exists\"}",
                "not-json"}) {
            var other = new ElasticsearchEvidenceIndex(properties(fake.url()));
            fake.respondWith(request -> new FakeElasticsearchServer.Response(400, body));
            assertThatThrownBy(other::ensureIndex)
                    .as("body %s", body)
                    .isInstanceOf(RetrievalUnavailableException.class)
                    .hasMessageContaining("HTTP 400")
                    .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                            .isEqualTo(RetrievalUnavailableException.ERROR_CODE));
        }
    }

    @Test
    void searchSendsFiltersSizeAndSortAndMapsHits() throws Exception {
        String searchResponse = """
                {"hits":{"hits":[
                  {"_id":"current-shop","_source":{"chunkId":"current-shop","documentVersion":2,
                   "sourceAnchor":"catalog/A#current-shop","text":"30 GEL",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "validFrom":"%s","validUntil":"%s",
                   "trust":"EXPERIENCE","knowledgeSpace":"retail","withdrawn":false}},
                  {"_id":"next-shop","_source":{"chunkId":"next-shop","documentVersion":1,
                   "sourceAnchor":"catalog/A#next-shop","text":"35 GEL",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"trust":"OFFICIAL",
                   "knowledgeSpace":"retail","withdrawn":false}}
                ]}}
                """.formatted(TODAY.toString(), TOMORROW.toString());
        respond(request -> request.path().equals(INDEX_PATH + "/_search")
                ? new FakeElasticsearchServer.Response(200, searchResponse)
                : new FakeElasticsearchServer.Response(404, "{}"));
        ensureAndClear();

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(fake.requests()).hasSize(1);
        var request = fake.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo(INDEX_PATH + "/_search");
        assertThat(request.header("content-type")).isEqualTo("application/json");
        JsonNode body = MAPPER.readTree(request.body());
        assertThat(body.path("size").asInt()).isEqualTo(2);
        assertThat(body.path("sort").get(0).path("chunkId").path("order").asText())
                .isEqualTo("asc");
        String raw = body.toString();
        assertThat(raw)
                .contains("\"dimensions.product\":\"A\"")
                .contains("\"dimensions.region\":\"GE\"")
                .contains("\"dimensions.channel\":\"shop\"")
                .contains("\"knowledgeSpace\":[\"retail\"]")
                .contains("\"withdrawn\":false")
                .contains("\"validFrom\":{\"lte\":\"" + TODAY + "\"}")
                .contains("\"validUntil\":{\"gt\":\"" + TODAY + "\"}")
                .contains("\"minimum_should_match\":1");

        assertThat(hits).containsExactly(
                new EvidenceHit("current-shop", 2, "catalog/A#current-shop", "30 GEL",
                        dims(), TODAY, TOMORROW, TrustLevel.EXPERIENCE),
                new EvidenceHit("next-shop", 1, "catalog/A#next-shop", "35 GEL",
                        dims(), null, null, TrustLevel.OFFICIAL));
    }

    @Test
    void searchFailsClosedForEmptyGrantsAndAllowsGenericDimensions() {
        var noGrants = query(Set.of(), TODAY, 5);
        assertThat(index.search(noGrants)).isEmpty();
        assertThat(fake.requests()).isEmpty();

        var travelQuery = new EvidenceQuery(new EvidenceQuery.Request("餐费",
                Map.of("city", "Tbilisi", "employeeLevel", "gold"), TODAY, 5), Set.of("travel"));
        respond(request -> request.path().equals(INDEX_PATH + "/_search")
                ? new FakeElasticsearchServer.Response(200, "{\"hits\":{\"hits\":[]}}")
                : new FakeElasticsearchServer.Response(404, "{}"));
        ensureAndClear();
        assertThat(index.search(travelQuery)).isEmpty();
        assertThat(fake.requests()).hasSize(1);
        String raw = fake.requests().get(0).body();
        assertThat(raw).contains("\"dimensions.city\":\"Tbilisi\"")
                .contains("\"dimensions.employeeLevel\":\"gold\"");
    }

    @Test
    void searchNon2xxAndMalformedResponsesSurfaceAsTypedFailures() {
        respond(request -> new FakeElasticsearchServer.Response(503,
                "{\"error\":\"unavailable\"}"));
        ensureAndClear();
        assertThatThrownBy(() -> index.search(query(RETAIL, TODAY, 5)))
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("HTTP 503")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(RetrievalUnavailableException.ERROR_CODE));

        respond(request -> new FakeElasticsearchServer.Response(200, "{\"hits\":{}}"));
        assertThatThrownBy(() -> index.search(query(RETAIL, TODAY, 5)))
                .isInstanceOf(RetrievalUnavailableException.class);
    }

    @Test
    void upsertCreatedFetchesViaMgetThenWritesDocument() throws Exception {
        var chunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of(), Map.of()));
            case INDEX_PATH + "/_doc/row" -> new FakeElasticsearchServer.Response(201,
                    "{\"result\":\"created\"}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        assertThat(index.upsert(chunk)).isEqualTo(UpsertOutcome.CREATED);

        assertThat(fake.requests()).hasSize(2);
        var mget = fake.requests().get(0);
        assertThat(mget.method()).isEqualTo("POST");
        assertThat(mget.path()).isEqualTo(INDEX_PATH + "/_mget");
        assertThat(MAPPER.readTree(mget.body()).path("ids").toString())
                .isEqualTo("[\"row\"]");
        var put = fake.requests().get(1);
        assertThat(put.method()).isEqualTo("PUT");
        assertThat(put.path()).isEqualTo(INDEX_PATH + "/_doc/row");
        assertThat(put.query()).isNull();
        JsonNode source = MAPPER.readTree(put.body());
        assertThat(source.path("chunkId").asText()).isEqualTo("row");
        assertThat(source.path("documentVersion").asLong()).isEqualTo(1);
        assertThat(source.path("sourceAnchor").asText()).isEqualTo("catalog/A#row");
        assertThat(source.path("text").asText()).isEqualTo("10 GEL");
        assertThat(source.path("dimensions").path("product").asText()).isEqualTo("A");
        assertThat(source.path("dimensions").path("region").asText()).isEqualTo("GE");
        assertThat(source.path("dimensions").path("channel").asText()).isEqualTo("shop");
        assertThat(source.path("validFrom").asText()).isEqualTo(YESTERDAY.toString());
        assertThat(source.path("trust").asText()).isEqualTo("OFFICIAL");
        assertThat(source.path("knowledgeSpace").asText()).isEqualTo("retail");
        assertThat(source.path("withdrawn").asBoolean()).isFalse();
    }

    @Test
    void upsertNewerVersionReplacesAndWritesDocument() throws Exception {
        var oldChunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        var newChunk = chunk("row", 2, "retail", "A", "GE", "shop", "30 GEL");
        respondWithLiveDocs(Map.of("row", oldChunk), 200, "{\"result\":\"updated\"}");
        ensureAndClear();

        assertThat(index.upsert(newChunk)).isEqualTo(UpsertOutcome.REPLACED);

        assertThat(fake.requests()).hasSize(2);
        assertThat(fake.requests().get(1).method()).isEqualTo("PUT");
        assertThat(fake.requests().get(1).path()).isEqualTo(INDEX_PATH + "/_doc/row");
        assertThat(fake.requests().get(1).query())
                .isEqualTo("if_seq_no=5&if_primary_term=1");
        JsonNode source = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(source.path("documentVersion").asLong()).isEqualTo(2);
        assertThat(source.path("text").asText()).isEqualTo("30 GEL");
    }

    @Test
    void upsertSameVersionIdenticalIsUnchangedWithoutWrite() {
        var chunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        respondWithLiveDocs(Map.of("row", chunk), 200, "{}");
        ensureAndClear();

        assertThat(index.upsert(chunk)).isEqualTo(UpsertOutcome.UNCHANGED);

        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void upsertSameVersionConflictThrowsWithoutWrite() {
        var stored = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        var conflicting = chunk("row", 1, "retail", "A", "GE", "shop", "30 GEL");
        respondWithLiveDocs(Map.of("row", stored), 200, "{}");
        ensureAndClear();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.upsert(conflicting))
                .withMessageContaining("Conflicting evidence for row version 1");
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void upsertStaleLowerVersionAndTombstoneReplayAreIgnored() {
        var v2 = chunk("row", 2, "retail", "A", "GE", "shop", "20 GEL");
        var v1 = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        respondWithLiveDocs(Map.of("row", v2), 200, "{}");
        ensureAndClear();

        assertThat(index.upsert(v1)).isEqualTo(UpsertOutcome.UNCHANGED);
        assertThat(fake.requests()).hasSize(1);

        fake.clearRequests();
        respond(request -> new FakeElasticsearchServer.Response(200,
                mgetResponse(List.of("row"), Map.of(), Map.of("row", 2L))));
        assertThat(index.upsert(v2)).isEqualTo(UpsertOutcome.UNCHANGED);
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void publishVersionValidatesBatchShapeBeforeAnyHttpCall() {
        var v1 = chunk("a", 1, "retail", "A", "GE", "shop", "1 GEL");
        var v2 = chunk("b", 2, "retail", "A", "GE", "shop", "2 GEL");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.publishVersion(List.of(v1, v2)))
                .withMessageContaining("one version");
        assertThat(fake.requests()).isEmpty();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.publishVersion(List.of(v1, v1)))
                .withMessageContaining("Duplicate chunk id: a");
        assertThat(fake.requests()).isEmpty();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.publishVersion(java.util.Arrays.asList(v1, null)))
                .withMessageContaining("must not contain null");
        assertThat(fake.requests()).isEmpty();

        index.publishVersion(List.of());
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void publishVersionFetchesCurrentDocsThenBulkWritesOnlyPlannedChunks() throws Exception {
        var base = chunk("batch-base", 1, "retail", "A", "GE", "shop", "base price");
        var upgrade = chunk("batch-upgrade", 1, "retail", "A", "GE", "shop", "upgrade price");
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("batch-base", "batch-upgrade"),
                            Map.of("batch-base", base), Map.of()));
            case INDEX_PATH + "/_bulk" -> new FakeElasticsearchServer.Response(200,
                    "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"batch-upgrade\","
                            + "\"status\":201}}]}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        index.publishVersion(List.of(base, upgrade));

        assertThat(fake.requests()).hasSize(2);
        var mget = fake.requests().get(0);
        assertThat(mget.method()).isEqualTo("POST");
        assertThat(mget.path()).isEqualTo(INDEX_PATH + "/_mget");
        assertThat(MAPPER.readTree(mget.body()).path("ids").toString())
                .isEqualTo("[\"batch-base\",\"batch-upgrade\"]");
        var bulk = fake.requests().get(1);
        assertThat(bulk.method()).isEqualTo("POST");
        assertThat(bulk.path()).isEqualTo(INDEX_PATH + "/_bulk");
        assertThat(bulk.header("content-type")).isEqualTo("application/x-ndjson");
        String[] lines = bulk.body().split("\n");
        assertThat(lines).hasSize(2);
        JsonNode action = MAPPER.readTree(lines[0]);
        assertThat(action.path("index").path("_index").asText()).isEqualTo(INDEX);
        assertThat(action.path("index").path("_id").asText()).isEqualTo("batch-upgrade");
        assertThat(action.path("index").has("if_seq_no")).isFalse();
        assertThat(action.path("index").has("if_primary_term")).isFalse();
        JsonNode source = MAPPER.readTree(lines[1]);
        assertThat(source.path("chunkId").asText()).isEqualTo("batch-upgrade");
        assertThat(source.path("text").asText()).isEqualTo("upgrade price");
        assertThat(source.path("withdrawn").asBoolean()).isFalse();
    }

    @Test
    void publishVersionConflictOrTombstoneReplayWritesNothing() {
        var base = chunk("batch-base", 1, "retail", "A", "GE", "shop", "base price");
        var newChunk = chunk("batch-new", 1, "retail", "A", "GE", "shop", "new price");
        var conflicting = chunk("batch-base", 1, "retail", "A", "GE", "shop", "changed base");
        respond(request -> request.path().equals(INDEX_PATH + "/_mget")
                ? new FakeElasticsearchServer.Response(200,
                        mgetResponse(List.of("batch-new", "batch-base"),
                                Map.of("batch-base", base), Map.of()))
                : new FakeElasticsearchServer.Response(200, "{\"errors\":false}"));
        ensureAndClear();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.publishVersion(List.of(newChunk, conflicting)))
                .withMessageContaining("Conflicting evidence for batch-base version 1");
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");

        fake.clearRequests();
        respond(request -> new FakeElasticsearchServer.Response(200,
                mgetResponse(List.of("batch-gone"), Map.of(), Map.of("batch-gone", 2L))));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> index.publishVersion(List.of(
                        chunk("batch-gone", 2, "retail", "A", "GE", "shop", "replay"))))
                .withMessageContaining("Withdrawn chunk batch-gone");
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void publishVersionStaleLowerBatchIsIgnoredWithoutBulkWrite() {
        var stored = chunk("row", 2, "retail", "A", "GE", "shop", "20 GEL");
        respondWithStoredDocs(Map.of("row", stored), Map.of());
        ensureAndClear();

        index.publishVersion(List.of(chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL")));

        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void publishVersionBulkPartialFailureThrowsTypedException() {
        var fresh = chunk("fresh", 1, "retail", "A", "GE", "shop", "10 GEL");
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("fresh"), Map.of(), Map.of()));
            case INDEX_PATH + "/_bulk" -> new FakeElasticsearchServer.Response(200,
                    "{\"errors\":true,\"items\":[{\"index\":{\"_id\":\"fresh\",\"status\":429,"
                            + "\"error\":{\"type\":\"es_rejected_execution_exception\"}}}]}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        assertThatThrownBy(() -> index.publishVersion(List.of(fresh)))
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("fresh")
                .hasMessageContaining("429");
    }

    @Test
    void withdrawWritesTombstoneAtStoredVersion() throws Exception {
        var live = chunk("row", 2, "retail", "A", "GE", "shop", "20 GEL");
        respondWithLiveDocs(Map.of("row", live), 200, "{\"result\":\"updated\"}");
        ensureAndClear();

        index.withdraw("row", 2);

        assertThat(fake.requests()).hasSize(2);
        var mget = fake.requests().get(0);
        assertThat(mget.path()).isEqualTo(INDEX_PATH + "/_mget");
        var put = fake.requests().get(1);
        assertThat(put.method()).isEqualTo("PUT");
        assertThat(put.path()).isEqualTo(INDEX_PATH + "/_doc/row");
        assertThat(put.query()).isEqualTo("if_seq_no=5&if_primary_term=1");
        JsonNode body = MAPPER.readTree(put.body());
        assertThat(body.path("chunkId").asText()).isEqualTo("row");
        assertThat(body.path("documentVersion").asLong()).isEqualTo(2);
        assertThat(body.path("withdrawn").asBoolean()).isTrue();
        assertThat(body.has("text")).isFalse();
    }

    @Test
    void withdrawIgnoresLowerVersionAndWritesHigherOrMissingTombstone() throws Exception {
        var live = chunk("row", 2, "retail", "A", "GE", "shop", "20 GEL");
        respondWithLiveDocs(Map.of("row", live), 200, "{}");
        ensureAndClear();

        index.withdraw("row", 1);
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");

        fake.clearRequests();
        respondWithLiveDocs(Map.of("row", live), 200, "{}");
        index.withdraw("row", 5);
        assertThat(fake.requests()).hasSize(2);
        assertThat(fake.requests().get(1).query())
                .isEqualTo("if_seq_no=5&if_primary_term=1");
        JsonNode higher = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(higher.path("documentVersion").asLong()).isEqualTo(5);
        assertThat(higher.path("withdrawn").asBoolean()).isTrue();

        fake.clearRequests();
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("missing"), Map.of(), Map.of()));
            case INDEX_PATH + "/_doc/missing" -> new FakeElasticsearchServer.Response(201, "{}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        index.withdraw("missing", 1);
        assertThat(fake.requests()).hasSize(2);
        assertThat(fake.requests().get(1).path()).isEqualTo(INDEX_PATH + "/_doc/missing");
        assertThat(fake.requests().get(1).query()).isNull();
    }

    @Test
    void withdrawRejectsMalformedArgumentsBeforeAnyHttpCall() {
        assertThatIllegalArgumentException().isThrownBy(() -> index.withdraw(" ", 1))
                .withMessageContaining("chunkId must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() -> index.withdraw("row", 0))
                .withMessageContaining("documentVersion must be positive");
        assertThatThrownBy(() -> index.withdraw(null, 1))
                .isInstanceOf(NullPointerException.class);
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void writeNon2xxResponsesMapToTypedFailures() {
        respond(request -> new FakeElasticsearchServer.Response(500,
                "{\"error\":\"boom\"}"));
        ensureAndClear();
        assertThatThrownBy(() -> index.upsert(
                chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL")))
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("HTTP 500");

        fake.clearRequests();
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of(), Map.of()));
            case INDEX_PATH + "/_bulk" -> new FakeElasticsearchServer.Response(503,
                    "{\"error\":\"unavailable\"}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        assertThatThrownBy(() -> index.publishVersion(
                List.of(chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL"))))
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("HTTP 503");
    }

    @Test
    void nanosecondValidityRoundTripsThroughIsoStringsAndRetryIsUnchanged() throws Exception {
        Instant nanosFrom = Instant.parse("2026-05-01T00:00:00.123456789Z");
        Instant nanosUntil = Instant.parse("2026-07-01T00:00:00.987654321Z");
        var hit = new EvidenceHit("nano", 1, "catalog/A#nano", "30 GEL",
                dims(), nanosFrom, nanosUntil, TrustLevel.OFFICIAL);
        var chunk = new IndexedChunk(hit, "retail");
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("nano"), Map.of(), Map.of()));
            case INDEX_PATH + "/_doc/nano" -> new FakeElasticsearchServer.Response(201, "{}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        assertThat(index.upsert(chunk)).isEqualTo(UpsertOutcome.CREATED);
        JsonNode written = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(written.path("validFrom").asText()).isEqualTo(nanosFrom.toString());
        assertThat(written.path("validUntil").asText()).isEqualTo(nanosUntil.toString());

        fake.clearRequests();
        respond(request -> request.path().equals(INDEX_PATH + "/_search")
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(chunk)))
                : new FakeElasticsearchServer.Response(404, "{}"));
        assertThat(index.search(query(RETAIL, TODAY, 5))).containsExactly(hit);

        fake.clearRequests();
        respond(request -> request.path().equals(INDEX_PATH + "/_mget")
                ? new FakeElasticsearchServer.Response(200,
                        mgetResponse(List.of("nano"), Map.of("nano", chunk), Map.of()))
                : new FakeElasticsearchServer.Response(404, "{}"));
        assertThat(index.upsert(chunk)).isEqualTo(UpsertOutcome.UNCHANGED);
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void mgetDocumentErrorFailsWithTypedException() {
        var chunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        respond(request -> request.path().equals(INDEX_PATH + "/_mget")
                ? new FakeElasticsearchServer.Response(200,
                        "{\"docs\":[{\"_id\":\"row\",\"status\":404,"
                                + "\"error\":{\"type\":\"index_not_found_exception\"}}]}")
                : new FakeElasticsearchServer.Response(404, "{}"));
        ensureAndClear();

        assertThatThrownBy(() -> index.upsert(chunk))
                .isInstanceOf(RetrievalUnavailableException.class);
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void mgetMissingRequestedEntryFailsWithTypedExceptionWithoutWriting() {
        var first = chunk("first", 1, "retail", "A", "GE", "shop", "1 GEL");
        var second = chunk("second", 1, "retail", "A", "GE", "shop", "2 GEL");
        respond(request -> request.path().equals(INDEX_PATH + "/_mget")
                ? new FakeElasticsearchServer.Response(200,
                        "{\"docs\":[{\"_id\":\"first\",\"found\":false}]}")
                : new FakeElasticsearchServer.Response(200, "{\"errors\":false}"));
        ensureAndClear();

        assertThatThrownBy(() -> index.publishVersion(List.of(first, second)))
                .isInstanceOf(RetrievalUnavailableException.class);
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
    }

    @Test
    void upsertRetriesWithFreshSequenceNumbersAfterVersionConflict() {
        var oldChunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        var newChunk = chunk("row", 2, "retail", "A", "GE", "shop", "30 GEL");
        AtomicInteger mgetCalls = new AtomicInteger();
        AtomicInteger putCalls = new AtomicInteger();
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of("row", oldChunk), Map.of(),
                            mgetCalls.incrementAndGet() == 1 ? 5 : 6, 1));
            case INDEX_PATH + "/_doc/row" -> putCalls.incrementAndGet() == 1
                    ? new FakeElasticsearchServer.Response(409, VERSION_CONFLICT_BODY)
                    : new FakeElasticsearchServer.Response(200, "{\"result\":\"updated\"}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        assertThat(index.upsert(newChunk)).isEqualTo(UpsertOutcome.REPLACED);

        assertThat(fake.requests()).hasSize(4);
        assertThat(fake.requests().get(0).path()).isEqualTo(INDEX_PATH + "/_mget");
        assertThat(fake.requests().get(1).path()).isEqualTo(INDEX_PATH + "/_doc/row");
        assertThat(fake.requests().get(1).query())
                .isEqualTo("if_seq_no=5&if_primary_term=1");
        assertThat(fake.requests().get(2).path()).isEqualTo(INDEX_PATH + "/_mget");
        assertThat(fake.requests().get(3).path()).isEqualTo(INDEX_PATH + "/_doc/row");
        assertThat(fake.requests().get(3).query())
                .isEqualTo("if_seq_no=6&if_primary_term=1");
    }

    @Test
    void upsertFailsAfterLimitedVersionConflictRetries() {
        var oldChunk = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        var newChunk = chunk("row", 2, "retail", "A", "GE", "shop", "30 GEL");
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of("row", oldChunk), Map.of()));
            case INDEX_PATH + "/_doc/row" -> new FakeElasticsearchServer.Response(409,
                    VERSION_CONFLICT_BODY);
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        assertThatThrownBy(() -> index.upsert(newChunk))
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("version conflict");
        assertThat(fake.requests()).filteredOn(
                request -> request.path().equals(INDEX_PATH + "/_mget")).hasSize(3);
        assertThat(fake.requests()).filteredOn(
                request -> request.path().equals(INDEX_PATH + "/_doc/row")).hasSize(3);
    }

    @Test
    void withdrawRetriesWithFreshSequenceNumbersAfterVersionConflict() {
        var live = chunk("row", 2, "retail", "A", "GE", "shop", "20 GEL");
        AtomicInteger mgetCalls = new AtomicInteger();
        AtomicInteger putCalls = new AtomicInteger();
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("row"), Map.of("row", live), Map.of(),
                            mgetCalls.incrementAndGet() == 1 ? 5 : 6, 1));
            case INDEX_PATH + "/_doc/row" -> putCalls.incrementAndGet() == 1
                    ? new FakeElasticsearchServer.Response(409, VERSION_CONFLICT_BODY)
                    : new FakeElasticsearchServer.Response(200, "{}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        index.withdraw("row", 2);

        assertThat(fake.requests()).hasSize(4);
        assertThat(fake.requests().get(1).query())
                .isEqualTo("if_seq_no=5&if_primary_term=1");
        assertThat(fake.requests().get(3).query())
                .isEqualTo("if_seq_no=6&if_primary_term=1");
    }

    @Test
    void publishVersionSendsConcurrencyMetadataAndRetriesBulkConflict() throws Exception {
        var existing = chunk("existing", 1, "retail", "A", "GE", "shop", "old price");
        var upgraded = chunk("existing", 2, "retail", "A", "GE", "shop", "new price");
        var fresh = chunk("fresh", 2, "retail", "A", "GE", "shop", "fresh price");
        AtomicInteger mgetCalls = new AtomicInteger();
        AtomicInteger bulkCalls = new AtomicInteger();
        respond(request -> switch (request.path()) {
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.of("existing", "fresh"),
                            Map.of("existing", existing), Map.of(),
                            mgetCalls.incrementAndGet() == 1 ? 5 : 6, 1));
            case INDEX_PATH + "/_bulk" -> bulkCalls.incrementAndGet() == 1
                    ? new FakeElasticsearchServer.Response(200,
                            "{\"errors\":true,\"items\":[{\"index\":{\"_id\":\"existing\","
                                    + "\"status\":409,\"error\":{\"type\":"
                                    + "\"version_conflict_engine_exception\"}}},"
                                    + "{\"index\":{\"_id\":\"fresh\",\"status\":201}}]}")
                    : new FakeElasticsearchServer.Response(200,
                            "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"existing\","
                                    + "\"status\":200}},{\"index\":{\"_id\":\"fresh\","
                                    + "\"status\":201}}]}");
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
        ensureAndClear();

        index.publishVersion(List.of(upgraded, fresh));

        assertThat(fake.requests()).hasSize(4);
        assertThat(MAPPER.readTree(fake.requests().get(0).body()).path("ids").toString())
                .isEqualTo("[\"existing\",\"fresh\"]");
        String[] firstBulkLines = fake.requests().get(1).body().split("\n");
        assertThat(firstBulkLines).hasSize(4);
        JsonNode firstExistingAction = MAPPER.readTree(firstBulkLines[0]).path("index");
        assertThat(firstExistingAction.path("_id").asText()).isEqualTo("existing");
        assertThat(firstExistingAction.path("if_seq_no").asLong()).isEqualTo(5);
        assertThat(firstExistingAction.path("if_primary_term").asLong()).isEqualTo(1);
        JsonNode firstFreshAction = MAPPER.readTree(firstBulkLines[2]).path("index");
        assertThat(firstFreshAction.path("_id").asText()).isEqualTo("fresh");
        assertThat(firstFreshAction.has("if_seq_no")).isFalse();
        assertThat(firstFreshAction.has("if_primary_term")).isFalse();

        String[] retryBulkLines = fake.requests().get(3).body().split("\n");
        assertThat(retryBulkLines).hasSize(4);
        JsonNode retryExistingAction = MAPPER.readTree(retryBulkLines[0]).path("index");
        assertThat(retryExistingAction.path("_id").asText()).isEqualTo("existing");
        assertThat(retryExistingAction.path("if_seq_no").asLong()).isEqualTo(6);
        assertThat(retryExistingAction.path("if_primary_term").asLong()).isEqualTo(1);
    }

    @Test
    void requestsSendBasicOrApiKeyAuthorizationHeaders() {
        fake.respondWith(request -> new FakeElasticsearchServer.Response(200,
                "{\"acknowledged\":true}"));
        var basicProperties = new ElasticsearchProperties(fake.url(), null, "alice", "secret",
                null, null, null);
        new ElasticsearchEvidenceIndex(basicProperties).ensureIndex();
        String expectedBasic = "Basic " + Base64.getEncoder()
                .encodeToString("alice:secret".getBytes(StandardCharsets.UTF_8));
        assertThat(fake.requests().get(0).header("authorization")).isEqualTo(expectedBasic);

        fake.clearRequests();
        var apiKeyProperties = new ElasticsearchProperties(fake.url(), null, null, null,
                "api-key-value", null, null);
        new ElasticsearchEvidenceIndex(apiKeyProperties).ensureIndex();
        assertThat(fake.requests().get(0).header("authorization"))
                .isEqualTo("ApiKey api-key-value");
    }

    private void respond(Function<FakeElasticsearchServer.Request, FakeElasticsearchServer.Response> other) {
        fake.respondWith(request -> {
            if ("PUT".equals(request.method()) && INDEX_PATH.equals(request.path())) {
                return new FakeElasticsearchServer.Response(200, "{\"acknowledged\":true}");
            }
            return other.apply(request);
        });
    }

    private void respondWithLiveDocs(Map<String, IndexedChunk> live, int writeStatus,
                                     String writeBody) {
        fake.respondWith(request -> switch (request.path()) {
            case INDEX_PATH -> new FakeElasticsearchServer.Response(200,
                    "{\"acknowledged\":true}");
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.copyOf(live.keySet()), live, Map.of()));
            default -> request.path().startsWith(INDEX_PATH + "/_doc/")
                    ? new FakeElasticsearchServer.Response(writeStatus, writeBody)
                    : new FakeElasticsearchServer.Response(404, "{}");
        });
    }

    private void respondWithStoredDocs(Map<String, IndexedChunk> live,
                                       Map<String, Long> tombstones) {
        fake.respondWith(request -> switch (request.path()) {
            case INDEX_PATH -> new FakeElasticsearchServer.Response(200,
                    "{\"acknowledged\":true}");
            case INDEX_PATH + "/_mget" -> new FakeElasticsearchServer.Response(200,
                    mgetResponse(List.copyOf(live.keySet()), live, tombstones));
            default -> new FakeElasticsearchServer.Response(404, "{}");
        });
    }

    private void ensureAndClear() {
        index.ensureIndex();
        fake.clearRequests();
    }

    private static ElasticsearchProperties properties(String url) {
        return new ElasticsearchProperties(url, null, null, null, null, null, null);
    }

    private static EvidenceQuery query(Set<String> grants, Instant at, int limit) {
        return new EvidenceQuery(new EvidenceQuery.Request("A 套餐在营业厅办理多少钱？",
                dims(), at, limit), grants);
    }

    private static IndexedChunk chunk(String id, long version, String space, String product,
                                      String region, String channel, String text) {
        return new IndexedChunk(new EvidenceHit(id, version, "catalog/" + product + "#" + id,
                text, Map.of("product", product, "region", region, "channel", channel),
                YESTERDAY, null, TrustLevel.OFFICIAL), space);
    }

    private static Map<String, String> dims() {
        return Map.of("product", "A", "region", "GE", "channel", "shop");
    }

    private static String searchResponse(List<IndexedChunk> chunks) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode hits = root.putObject("hits").putArray("hits");
        for (IndexedChunk chunk : chunks) {
            ObjectNode hit = hits.addObject();
            hit.put("_id", chunk.hit().chunkId());
            hit.set("_source", ElasticsearchQueryBuilder.liveDocument(chunk));
        }
        return root.toString();
    }

    private static String mgetResponse(List<String> requestedIds, Map<String, IndexedChunk> live,
                                       Map<String, Long> tombstones) {
        return mgetResponse(requestedIds, live, tombstones, STORED_SEQ_NO, STORED_PRIMARY_TERM);
    }

    private static String mgetResponse(List<String> requestedIds, Map<String, IndexedChunk> live,
                                       Map<String, Long> tombstones, long seqNo,
                                       long primaryTerm) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode docs = root.putArray("docs");
        Map<String, IndexedChunk> liveCopy = new LinkedHashMap<>(live);
        for (String id : requestedIds) {
            ObjectNode doc = docs.addObject();
            doc.put("_id", id);
            IndexedChunk chunk = liveCopy.remove(id);
            if (chunk != null) {
                doc.put("found", true);
                doc.put("_seq_no", seqNo);
                doc.put("_primary_term", primaryTerm);
                doc.set("_source", ElasticsearchQueryBuilder.liveDocument(chunk));
            } else if (tombstones.containsKey(id)) {
                doc.put("found", true);
                doc.put("_seq_no", seqNo);
                doc.put("_primary_term", primaryTerm);
                doc.set("_source", ElasticsearchQueryBuilder.tombstoneDocument(id, tombstones.get(id)));
            } else {
                doc.put("found", false);
            }
        }
        liveCopy.forEach((id, chunk) -> {
            ObjectNode doc = docs.addObject();
            doc.put("_id", id);
            doc.put("found", true);
            doc.put("_seq_no", seqNo);
            doc.put("_primary_term", primaryTerm);
            doc.set("_source", ElasticsearchQueryBuilder.liveDocument(chunk));
        });
        return root.toString();
    }
}
