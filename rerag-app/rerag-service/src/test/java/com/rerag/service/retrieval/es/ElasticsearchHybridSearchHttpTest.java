package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.common.ReragException;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.Reranker;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.ScriptedEmbeddingProvider;
import com.rerag.service.retrieval.ScriptedReranker;
import com.rerag.service.retrieval.TrustLevel;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticsearchHybridSearchHttpTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INDEX = "rerag-evidence";
    private static final String INDEX_PATH = "/" + INDEX;
    private static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant YESTERDAY = TODAY.minusSeconds(86400);
    private static final String QUESTION = "A 套餐在营业厅办理多少钱？";
    private static final Set<String> RETAIL = Set.of("retail");
    private static final float[] QUERY_VECTOR = {0.25f, -0.5f, 0.75f};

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
    void hybridDisabledPreservesLegacyRequestAndNeverCallsProviders() throws Exception {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ScriptedReranker reranker = ScriptedReranker.ordering("b", "a");
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(false, 3, 50, 100, 60, null), embeddings, reranker);
        respondSearch(request -> new FakeElasticsearchServer.Response(200,
                searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a", "b");
        assertThat(fake.requests()).hasSize(1);
        JsonNode body = MAPPER.readTree(fake.requests().get(0).body());
        assertThat(body.path("size").asInt()).isEqualTo(2);
        assertThat(body.path("sort").get(0).path("chunkId").path("order").asText())
                .isEqualTo("asc");
        JsonNode bool = body.path("query").path("bool");
        assertThat(bool.path("filter")).hasSize(7);
        assertThat(bool.has("must")).isFalse();
        assertThat(body.has("knn")).isFalse();
        assertThat(embeddings.singleCalls()).isEmpty();
        assertThat(embeddings.batchCalls()).isEmpty();
        assertThat(reranker.calls()).isEmpty();
    }

    @Test
    void hybridEnabledSendsBm25AndKnnLegsWithIdenticalFiltersThenFusesWithRrf()
            throws Exception {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 2, 4, 60, null), embeddings, null);
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(b, c)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 3));

        // b = 1/62 + 1/61, a = 1/61, c = 1/62
        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a", "c");
        assertThat(fake.requests()).hasSize(2);

        JsonNode bm25 = MAPPER.readTree(fake.requests().get(0).body());
        assertThat(bm25.path("size").asInt()).isEqualTo(2);
        JsonNode bm25Bool = bm25.path("query").path("bool");
        assertFilters(bm25Bool.path("filter"));
        JsonNode must = bm25Bool.path("must");
        assertThat(must).hasSize(1);
        assertThat(must.get(0).path("multi_match").path("query").asText())
                .isEqualTo(QUESTION);
        assertThat(must.get(0).path("multi_match").path("fields").toString())
                .isEqualTo("[\"text\"]");
        assertThat(bm25.has("sort")).isFalse();

        JsonNode knnBody = MAPPER.readTree(fake.requests().get(1).body());
        assertThat(knnBody.path("size").asInt()).isEqualTo(2);
        JsonNode knn = knnBody.path("knn");
        assertThat(knn.path("field").asText()).isEqualTo("vector");
        assertThat(knn.path("k").asInt()).isEqualTo(2);
        assertThat(knn.path("num_candidates").asInt()).isEqualTo(4);
        assertThat(knn.path("query_vector")).hasSize(3);
        assertThat(knn.path("query_vector").get(0).floatValue()).isEqualTo(0.25f);
        assertThat(knn.path("query_vector").get(1).floatValue()).isEqualTo(-0.5f);
        assertThat(knn.path("query_vector").get(2).floatValue()).isEqualTo(0.75f);
        assertFilters(knn.path("filter"));
        assertThat(embeddings.singleCalls()).containsExactly(QUESTION);
        assertThat(embeddings.batchCalls()).isEmpty();
    }

    @Test
    void equalRankFusionTiesBreakByChunkIdAscending() {
        var a = chunk("a", "10 GEL");
        var z = chunk("z", "20 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 1, 2, 60, null), embeddings, null);
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(a)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(z))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a", "z");
    }

    @Test
    void rerankerReordersTopFusedCandidatesAndFinalResultIsLimited() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ScriptedReranker reranker = ScriptedReranker.ordering("a", "b");
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, 2), embeddings, reranker);
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(b, c)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        // Fused order is b, a, c; rerankLimit=2 passes b, a; reranker returns a, b.
        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a", "b");
        assertThat(reranker.calls()).hasSize(1);
        assertThat(reranker.calls().get(0).query()).isEqualTo(QUESTION);
        assertThat(reranker.calls().get(0).candidates())
                .extracting(EvidenceHit::chunkId).containsExactly("b", "a");
        assertThat(reranker.calls().get(0).limit()).isEqualTo(2);
    }

    @Test
    void rerankerFailureFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ScriptedReranker reranker = ScriptedReranker.failing(new IllegalStateException("down"));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, reranker);
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(b, c)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a");
        assertThat(reranker.calls()).hasSize(1);
    }

    @Test
    void rerankerReturningUnknownCandidateFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        Reranker rogue = (question, candidates, limit) ->
                List.of(new EvidenceHit("not-a-candidate", 1, "x", "y", "A", "GE", "shop",
                        YESTERDAY, null, TrustLevel.OFFICIAL));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, rogue);
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(b)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a");
    }

    @Test
    void queryEmbeddingWithNonFiniteValuesDegradesToBm25Only() throws Exception {
        var a = chunk("a", "10 GEL");
        respondSearch(request -> new FakeElasticsearchServer.Response(200,
                searchResponse(List.of(a))));
        for (float[] badVector : new float[][]{
                {0.1f, Float.NaN, 0.2f},
                {0.1f, Float.POSITIVE_INFINITY, 0.2f},
                {0.1f, Float.NEGATIVE_INFINITY, 0.2f}}) {
            ScriptedEmbeddingProvider embeddings =
                    ScriptedEmbeddingProvider.returning(Map.of(QUESTION, badVector));
            ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                    properties(true, 3, 50, 100, 60, null), embeddings, null);
            index.ensureIndex();
            fake.clearRequests();

            List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 5));

            assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a");
            assertThat(fake.requests()).hasSize(1);
            assertThat(MAPPER.readTree(fake.requests().get(0).body()).has("knn")).isFalse();
        }
    }

    @Test
    void rerankerReturningEmptyListFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        Reranker empty = (question, candidates, limit) -> List.of();
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, empty);
        respondFusedSearch(a, b, c);
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a");
    }

    @Test
    void rerankerReturningDuplicateIdsFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        Reranker duplicates = (question, candidates, limit) ->
                List.of(a.hit(), a.hit(), c.hit());
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, duplicates);
        respondFusedSearch(a, b, c);
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 3));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a", "c");
    }

    @Test
    void rerankerAlteringMetadataFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        var altered = new EvidenceHit("a", 1, "catalog/A#a", "tampered",
                "A", "GE", "shop", YESTERDAY, null, TrustLevel.EXPERIENCE);
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        Reranker altering = (question, candidates, limit) ->
                List.of(altered, b.hit(), c.hit());
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, altering);
        respondFusedSearch(a, b, c);
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 3));

        assertThat(hits).containsExactly(b.hit(), a.hit(), c.hit());
    }

    @Test
    void rerankerReturningAnIncompleteSubsetFallsBackToRrfOrder() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        Reranker subset = (question, candidates, limit) -> List.of(a.hit());
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, subset);
        respondFusedSearch(a, b, c);
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a");
    }

    @Test
    void rerankerMayReturnTheTopLimitedSubsetOfTheCandidatePool() {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        var c = chunk("c", "30 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ScriptedReranker reranker = ScriptedReranker.ordering("c", "a", "b");
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, reranker);
        respondFusedSearch(a, b, c);
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("c", "a");
        assertThat(reranker.calls().get(0).candidates())
                .extracting(EvidenceHit::chunkId).containsExactly("b", "a", "c");
    }

    @Test
    void hybridEnsureIndexAcceptsCompatibleExistingVectorMapping() {
        String mapping = """
                {"rerag-evidence":{"mappings":{"properties":{
                  "vector":{"type":"dense_vector","dims":3,"similarity":"cosine"}}}}}
                """;
        respondExistingHybridIndex(mapping);
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), null, null);

        index.ensureIndex();

        assertThat(fake.requests()).hasSize(2);
        assertThat(fake.requests().get(0).method()).isEqualTo("PUT");
        assertThat(fake.requests().get(1).method()).isEqualTo("GET");
        assertThat(fake.requests().get(1).path()).isEqualTo(INDEX_PATH + "/_mapping");
        fake.clearRequests();
        index.ensureIndex();
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void hybridEnsureIndexRejectsExistingMappingWithoutVectorField() {
        respondExistingHybridIndex("""
                {"rerag-evidence":{"mappings":{"properties":{
                  "text":{"type":"text"}}}}}
                """);
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), null, null);

        assertThatThrownBy(index::ensureIndex)
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("vector")
                .hasMessageContaining("recreate")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(RetrievalUnavailableException.ERROR_CODE));
        assertThat(fake.requests()).hasSize(2);
    }

    @Test
    void hybridEnsureIndexRejectsExistingMappingWithDifferentDimsOrSimilarity() {
        respondExistingHybridIndex("""
                {"rerag-evidence":{"mappings":{"properties":{
                  "vector":{"type":"dense_vector","dims":768,"similarity":"cosine"}}}}}
                """);
        ElasticsearchEvidenceIndex wrongDims = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), null, null);
        assertThatThrownBy(wrongDims::ensureIndex)
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("vector")
                .hasMessageContaining("768")
                .hasMessageContaining("recreate");

        respondExistingHybridIndex("""
                {"rerag-evidence":{"mappings":{"properties":{
                  "vector":{"type":"dense_vector","dims":3,"similarity":"dot_product"}}}}}
                """);
        ElasticsearchEvidenceIndex wrongSimilarity = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), null, null);
        assertThatThrownBy(wrongSimilarity::ensureIndex)
                .isInstanceOf(RetrievalUnavailableException.class)
                .hasMessageContaining("similarity")
                .hasMessageContaining("recreate");
    }

    @Test
    void statefulFakeServesStoredMappingForExistingHybridIndex() throws Exception {
        try (StatefulFakeElasticsearchServer stateful = StatefulFakeElasticsearchServer.start()) {
            ElasticsearchProperties compatibleProperties = new ElasticsearchProperties(
                    stateful.url(), null, null, null, null, null, null,
                    true, 3, 50, 100, 60, null);
            new ElasticsearchEvidenceIndex(compatibleProperties, null, null).ensureIndex();
            new ElasticsearchEvidenceIndex(compatibleProperties, null, null).ensureIndex();

            ElasticsearchEvidenceIndex mismatched = new ElasticsearchEvidenceIndex(
                    new ElasticsearchProperties(stateful.url(), null, null, null, null, null, null,
                            true, 2, 50, 100, 60, null), null, null);
            assertThatThrownBy(mismatched::ensureIndex)
                    .isInstanceOf(RetrievalUnavailableException.class)
                    .hasMessageContaining("recreate");
        }
    }

    @Test
    void embeddingFailureDegradesToBm25Only() throws Exception {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.failing(new IllegalStateException("embedding down"));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, null);
        respondSearch(request -> new FakeElasticsearchServer.Response(200,
                searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 5));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a", "b");
        assertThat(fake.requests()).hasSize(1);
        JsonNode body = MAPPER.readTree(fake.requests().get(0).body());
        assertThat(body.path("query").path("bool").path("must").get(0)
                .path("multi_match").path("query").asText()).isEqualTo(QUESTION);
        assertThat(body.has("knn")).isFalse();
        assertThat(embeddings.singleCalls()).hasSize(1);
    }

    @Test
    void queryEmbeddingDimensionMismatchDegradesToBm25Only() throws Exception {
        var a = chunk("a", "10 GEL");
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, new float[]{1f, 2f}));
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, null);
        respondSearch(request -> new FakeElasticsearchServer.Response(200,
                searchResponse(List.of(a))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 5));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("a");
        assertThat(fake.requests()).hasSize(1);
        assertThat(MAPPER.readTree(fake.requests().get(0).body()).has("knn")).isFalse();
    }

    @Test
    void hybridWithoutEmbeddingProviderStillUsesBm25AndOptionalReranker() throws Exception {
        var a = chunk("a", "10 GEL");
        var b = chunk("b", "20 GEL");
        ScriptedReranker reranker = ScriptedReranker.ordering("b", "a");
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), null, reranker);
        respondSearch(request -> new FakeElasticsearchServer.Response(200,
                searchResponse(List.of(a, b))));
        ensureAndClear(index);

        List<EvidenceHit> hits = index.search(query(RETAIL, TODAY, 2));

        assertThat(hits).extracting(EvidenceHit::chunkId).containsExactly("b", "a");
        assertThat(fake.requests()).hasSize(1);
        assertThat(MAPPER.readTree(fake.requests().get(0).body()).has("knn")).isFalse();
        assertThat(reranker.calls()).hasSize(1);
    }

    @Test
    void emptyGrantsAndNullProductFailClosedBeforeHttpOrModelCalls() {
        ScriptedEmbeddingProvider embeddings =
                ScriptedEmbeddingProvider.returning(Map.of(QUESTION, QUERY_VECTOR));
        ScriptedReranker reranker = ScriptedReranker.ordering("a");
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(
                properties(true, 3, 50, 100, 60, null), embeddings, reranker);
        fake.clearRequests();

        assertThat(index.search(query(Set.of(), TODAY, 5))).isEmpty();
        var freeText = new EvidenceQuery(
                new EvidenceQuery.Request(QUESTION, null, "GE", "shop", TODAY, 5), RETAIL);
        assertThatThrownBy(() -> index.search(freeText))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("exact product code");

        assertThat(fake.requests()).isEmpty();
        assertThat(embeddings.singleCalls()).isEmpty();
        assertThat(embeddings.batchCalls()).isEmpty();
        assertThat(reranker.calls()).isEmpty();
    }

    @Test
    void mappingIncludesDenseVectorOnlyWhenHybridEnabled() throws Exception {
        fake.respondWith(request -> new FakeElasticsearchServer.Response(200,
                "{\"acknowledged\":true}"));
        new ElasticsearchEvidenceIndex(
                properties(true, 768, 50, 100, 60, null), null, null).ensureIndex();
        JsonNode hybridMapping = MAPPER.readTree(fake.requests().get(0).body())
                .path("mappings").path("properties").path("vector");
        assertThat(hybridMapping.path("type").asText()).isEqualTo("dense_vector");
        assertThat(hybridMapping.path("dims").asInt()).isEqualTo(768);
        assertThat(hybridMapping.path("similarity").asText()).isEqualTo("cosine");

        fake.clearRequests();
        new ElasticsearchEvidenceIndex(
                properties(false, 768, 50, 100, 60, null), null, null).ensureIndex();
        JsonNode plainMapping = MAPPER.readTree(fake.requests().get(0).body())
                .path("mappings").path("properties");
        assertThat(plainMapping.has("vector")).isFalse();
    }

    @Test
    void hybridSearchForwardsAuthorizationAndTypedFailures() {
        var props = new ElasticsearchProperties(fake.url(), null, null, null, null, null, null,
                true, 3, 50, 100, 60, null);
        ElasticsearchEvidenceIndex index = new ElasticsearchEvidenceIndex(props,
                ScriptedEmbeddingProvider.failing(new IllegalStateException("down")), null);
        respondSearch(request -> new FakeElasticsearchServer.Response(503,
                "{\"error\":\"unavailable\"}"));
        ensureAndClear(index);

        assertThatThrownBy(() -> index.search(query(RETAIL, TODAY, 5)))
                .isInstanceOf(com.rerag.service.retrieval.RetrievalUnavailableException.class)
                .hasMessageContaining("HTTP 503")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(com.rerag.service.retrieval.RetrievalUnavailableException
                                .ERROR_CODE));
    }

    private void assertFilters(JsonNode filters) {
        assertThat(filters.isArray()).isTrue();
        assertThat(filters).hasSize(7);
        List<String> product = new ArrayList<>();
        List<String> region = new ArrayList<>();
        List<String> channel = new ArrayList<>();
        List<String> withdrawn = new ArrayList<>();
        List<String> spaces = new ArrayList<>();
        boolean validFrom = false;
        boolean validUntil = false;
        for (JsonNode filter : filters) {
            if (filter.path("term").has("productCode")) {
                product.add(filter.path("term").path("productCode").asText());
            }
            if (filter.path("term").has("region")) {
                region.add(filter.path("term").path("region").asText());
            }
            if (filter.path("term").has("channel")) {
                channel.add(filter.path("term").path("channel").asText());
            }
            if (filter.path("term").has("withdrawn")) {
                withdrawn.add(filter.path("term").path("withdrawn").asText());
            }
            if (filter.path("terms").has("knowledgeSpace")) {
                filter.path("terms").path("knowledgeSpace").forEach(node -> spaces.add(node.asText()));
            }
            for (JsonNode should : filter.path("bool").path("should")) {
                if (should.path("range").has("validFrom")) {
                    validFrom = true;
                }
                if (should.path("range").has("validUntil")) {
                    validUntil = true;
                }
            }
        }
        assertThat(product).containsExactly("A");
        assertThat(region).containsExactly("GE");
        assertThat(channel).containsExactly("shop");
        assertThat(withdrawn).containsExactly("false");
        assertThat(spaces).containsExactly("retail");
        assertThat(validFrom).isTrue();
        assertThat(validUntil).isTrue();
    }

    private void respondFusedSearch(IndexedChunk a, IndexedChunk b, IndexedChunk c) {
        respondSearch(request -> isKnn(request)
                ? new FakeElasticsearchServer.Response(200, searchResponse(List.of(b, c)))
                : new FakeElasticsearchServer.Response(200, searchResponse(List.of(a, b))));
    }

    private void respondExistingHybridIndex(String mappingJson) {
        fake.respondWith(request -> {
            if ("PUT".equals(request.method()) && INDEX_PATH.equals(request.path())) {
                return new FakeElasticsearchServer.Response(400,
                        "{\"error\":{\"type\":\"resource_already_exists_exception\"},"
                                + "\"status\":400}");
            }
            if ("GET".equals(request.method())
                    && (INDEX_PATH + "/_mapping").equals(request.path())) {
                return new FakeElasticsearchServer.Response(200, mappingJson);
            }
            return new FakeElasticsearchServer.Response(404, "{}");
        });
    }

    private void respondSearch(Function<FakeElasticsearchServer.Request,
            FakeElasticsearchServer.Response> search) {
        fake.respondWith(request -> {
            if ("PUT".equals(request.method()) && INDEX_PATH.equals(request.path())) {
                return new FakeElasticsearchServer.Response(200, "{\"acknowledged\":true}");
            }
            if ("POST".equals(request.method())
                    && (INDEX_PATH + "/_search").equals(request.path())) {
                return search.apply(request);
            }
            return new FakeElasticsearchServer.Response(404, "{}");
        });
    }

    private void ensureAndClear(ElasticsearchEvidenceIndex index) {
        index.ensureIndex();
        fake.clearRequests();
    }

    private static boolean isKnn(FakeElasticsearchServer.Request request) {
        try {
            return MAPPER.readTree(request.body()).has("knn");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private ElasticsearchProperties properties(boolean hybridEnabled, int dims,
                                               int candidates, int numCandidates,
                                               int rrfK, Integer rerankLimit) {
        return new ElasticsearchProperties(fake.url(), null, null, null, null, null, null,
                hybridEnabled, dims, candidates, numCandidates, rrfK, rerankLimit);
    }

    private static EvidenceQuery query(Set<String> grants, Instant at, int limit) {
        return new EvidenceQuery(
                new EvidenceQuery.Request(QUESTION, "A", "GE", "shop", at, limit), grants);
    }

    private static IndexedChunk chunk(String id, String text) {
        return new IndexedChunk(new EvidenceHit(id, 1, "catalog/A#" + id, text,
                "A", "GE", "shop", YESTERDAY, null, TrustLevel.OFFICIAL), "retail");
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
}
