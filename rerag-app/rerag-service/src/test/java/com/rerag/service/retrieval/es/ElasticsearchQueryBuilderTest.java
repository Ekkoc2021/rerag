package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ElasticsearchQueryBuilderTest {

    @Test
    void documentFilterIsAddedToBothLegsAlongsideAuthorization() {
        var query = new EvidenceQuery(new EvidenceQuery.Request("topic",Map.of("region","north"),
                Instant.EPOCH,5),Set.of("course"),"intro");
        var lexical = ElasticsearchQueryBuilder.bm25SearchRequest(query,20);
        var dense = ElasticsearchQueryBuilder.knnSearchRequest(query,new float[]{1,2},20,50);
        assertThat(lexical.at("/query/bool/must/0/multi_match/fields").toString())
                .contains("sourceAnchor.heading", "text");
        var filters = lexical.at("/query/bool/filter");
        assertThat(filters).isEqualTo(dense.at("/knn/filter"));
        assertThat(filters.toString()).contains("intro:", "prefix", "chunkId", "withdrawn",
                "course", "dimensions.region", "validFrom", "validUntil");
    }

    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00.123456789Z");

    @Test
    void buildSearchRequestAppliesEveryExactFilterBeforeSizeAndSortsByChunkId() {
        var query = new EvidenceQuery(
                new EvidenceQuery.Request("A 套餐多少钱？", dims(), AS_OF, 2),
                Set.of("retail", "private"));

        ObjectNode body = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();

        assertThat(body.path("size").asInt()).isEqualTo(2);
        assertThat(body.path("sort")).hasSize(1);
        assertThat(body.path("sort").get(0).path("chunkId").path("order").asText())
                .isEqualTo("asc");

        JsonNode filters = body.path("query").path("bool").path("filter");
        assertThat(filters.isArray()).isTrue();
        assertThat(filters).hasSize(7);
        assertThat(termValue(filters, "dimensions.product")).isEqualTo("A");
        assertThat(termValue(filters, "dimensions.region")).isEqualTo("GE");
        assertThat(termValue(filters, "dimensions.channel")).isEqualTo("shop");
        assertThat(termValue(filters, "withdrawn")).isEqualTo("false");
        assertThat(termsValues(filters, "knowledgeSpace")).containsExactly("private", "retail");

        JsonNode validFromGroup = validityGroup(filters, "validFrom");
        assertThat(validFromGroup.path("bool").path("minimum_should_match").asInt()).isEqualTo(1);
        JsonNode validFromShould = validFromGroup.path("bool").path("should");
        assertThat(validFromShould.get(0).path("range").path("validFrom").path("lte").asText())
                .isEqualTo(AS_OF.toString());
        assertThat(validFromShould.get(0).path("range").path("validFrom").has("lt")).isFalse();
        assertThat(existsField(validFromShould.get(1).path("bool").path("must_not"), "validFrom"))
                .isTrue();

        JsonNode validUntilGroup = validityGroup(filters, "validUntil");
        assertThat(validUntilGroup.path("bool").path("minimum_should_match").asInt()).isEqualTo(1);
        JsonNode validUntilShould = validUntilGroup.path("bool").path("should");
        assertThat(validUntilShould.get(0).path("range").path("validUntil").path("gt").asText())
                .isEqualTo(AS_OF.toString());
        assertThat(validUntilShould.get(0).path("range").path("validUntil").has("gte")).isFalse();
        assertThat(existsField(validUntilShould.get(1).path("bool").path("must_not"), "validUntil"))
                .isTrue();
    }

    @Test
    void emptyGrantSetFailsClosedWithoutBuildingASearchQuery() {
        var query = new EvidenceQuery(
                new EvidenceQuery.Request("A 套餐多少钱？", dims(), AS_OF, 2),
                Set.of());

        Optional<ObjectNode> request = ElasticsearchQueryBuilder.searchRequest(query);

        assertThat(request).isEmpty();
    }

    @Test
    void emptyDimensionsApplyNoDimensionFilterAndGenericDimensionsUseFlattenedTerms() {
        var emptyQuery = new EvidenceQuery(
                new EvidenceQuery.Request("free text", java.util.Map.of(), AS_OF, 2),
                Set.of("retail"));
        JsonNode emptyFilters = ElasticsearchQueryBuilder.searchRequest(emptyQuery)
                .orElseThrow().path("query").path("bool").path("filter");
        assertThat(emptyFilters).hasSize(4);

        var travelQuery = new EvidenceQuery(new EvidenceQuery.Request("餐费", java.util.Map.of(
                "city", "Tbilisi", "employeeLevel", "gold"), AS_OF, 2), Set.of("travel"));
        JsonNode filters = ElasticsearchQueryBuilder.searchRequest(travelQuery)
                .orElseThrow().path("query").path("bool").path("filter");
        assertThat(termValue(filters, "dimensions.city")).isEqualTo("Tbilisi");
        assertThat(termValue(filters, "dimensions.employeeLevel")).isEqualTo("gold");
        assertThat(filters).hasSize(6);
    }

    @Test
    void liveAndTombstoneDocumentsRoundTripApplicabilityMetadata() {
        Instant from = Instant.parse("2026-05-01T00:00:00.123456789Z");
        Instant until = Instant.parse("2026-07-01T00:00:00.987654321Z");
        var hit = new EvidenceHit("chunk-1", 3, "catalog/A#chunk-1", "30 GEL",
                dims(), from, until, TrustLevel.EXPERIENCE);
        ObjectNode live = ElasticsearchQueryBuilder.liveDocument(new IndexedChunk(hit, "retail"));

        assertThat(live.path("chunkId").asText()).isEqualTo("chunk-1");
        assertThat(live.path("documentVersion").asLong()).isEqualTo(3);
        assertThat(live.path("sourceAnchor").asText()).isEqualTo("catalog/A#chunk-1");
        assertThat(live.path("text").asText()).isEqualTo("30 GEL");
        assertThat(live.path("dimensions").path("product").asText()).isEqualTo("A");
        assertThat(live.path("dimensions").path("region").asText()).isEqualTo("GE");
        assertThat(live.path("dimensions").path("channel").asText()).isEqualTo("shop");
        assertThat(live.has("productCode")).isFalse();
        assertThat(live.path("validFrom").isTextual()).isTrue();
        assertThat(live.path("validFrom").asText()).isEqualTo(from.toString());
        assertThat(live.path("validUntil").isTextual()).isTrue();
        assertThat(live.path("validUntil").asText()).isEqualTo(until.toString());
        assertThat(live.path("trust").asText()).isEqualTo("EXPERIENCE");
        assertThat(live.path("knowledgeSpace").asText()).isEqualTo("retail");
        assertThat(live.path("withdrawn").asBoolean()).isFalse();

        var unbounded = new EvidenceHit("chunk-2", 1, "catalog/A#chunk-2", "10 GEL",
                dims(), null, null, TrustLevel.OFFICIAL);
        ObjectNode unboundedDoc =
                ElasticsearchQueryBuilder.liveDocument(new IndexedChunk(unbounded, "retail"));
        assertThat(unboundedDoc.has("validFrom")).isFalse();
        assertThat(unboundedDoc.has("validUntil")).isFalse();

        ObjectNode tombstone = ElasticsearchQueryBuilder.tombstoneDocument("chunk-1", 4);
        assertThat(tombstone.path("chunkId").asText()).isEqualTo("chunk-1");
        assertThat(tombstone.path("documentVersion").asLong()).isEqualTo(4);
        assertThat(tombstone.path("withdrawn").asBoolean()).isTrue();
        assertThat(tombstone.has("text")).isFalse();
        assertThat(tombstone.has("knowledgeSpace")).isFalse();
    }

    @Test
    void mappingDefinesKeywordNumericDateAndBooleanFields() {
        ObjectNode mapping = ElasticsearchQueryBuilder.indexMapping();
        JsonNode properties = mapping.path("mappings").path("properties");

        assertThat(properties.path("chunkId").path("type").asText()).isEqualTo("keyword");
        assertThat(properties.path("documentVersion").path("type").asText()).isEqualTo("long");
        assertThat(properties.path("sourceAnchor").path("type").asText()).isEqualTo("keyword");
        assertThat(properties.path("text").path("type").asText()).isEqualTo("text");
        assertThat(properties.path("dimensions").path("type").asText()).isEqualTo("flattened");
        assertThat(properties.has("productCode")).isFalse();
        assertThat(properties.has("region")).isFalse();
        assertThat(properties.has("channel")).isFalse();
        assertThat(properties.path("validFrom").path("type").asText()).isEqualTo("date_nanos");
        assertThat(properties.path("validFrom").path("format").asText())
                .isEqualTo("strict_date_optional_time_nanos");
        assertThat(properties.path("validUntil").path("type").asText()).isEqualTo("date_nanos");
        assertThat(properties.path("validUntil").path("format").asText())
                .isEqualTo("strict_date_optional_time_nanos");
        assertThat(properties.path("trust").path("type").asText()).isEqualTo("keyword");
        assertThat(properties.path("knowledgeSpace").path("type").asText()).isEqualTo("keyword");
        assertThat(properties.path("withdrawn").path("type").asText()).isEqualTo("boolean");
        assertThat(properties.has("vector")).isFalse();
    }

    @Test
    void mappingAddsDenseVectorOnlyWhenHybridIsEnabled() {
        JsonNode disabled = ElasticsearchQueryBuilder.indexMapping(false, 1024)
                .path("mappings").path("properties");
        assertThat(disabled.has("vector")).isFalse();

        JsonNode enabled = ElasticsearchQueryBuilder.indexMapping(true, 768)
                .path("mappings").path("properties").path("vector");
        assertThat(enabled.path("type").asText()).isEqualTo("dense_vector");
        assertThat(enabled.path("dims").asInt()).isEqualTo(768);
        assertThat(enabled.path("similarity").asText()).isEqualTo("cosine");
    }

    @Test
    void hybridBm25RequestKeepsFiltersAndAddsMultiMatchWithoutChunkIdSort() {
        var query = new EvidenceQuery(
                new EvidenceQuery.Request("A 套餐多少钱？", dims(), AS_OF, 2),
                Set.of("retail", "private"));

        ObjectNode body = ElasticsearchQueryBuilder.bm25SearchRequest(query, 50);

        assertThat(body.path("size").asInt()).isEqualTo(50);
        assertThat(body.has("sort")).isFalse();
        JsonNode bool = body.path("query").path("bool");
        JsonNode filters = bool.path("filter");
        assertThat(filters.isArray()).isTrue();
        assertThat(filters).hasSize(7);
        assertThat(termValue(filters, "dimensions.product")).isEqualTo("A");
        assertThat(termValue(filters, "dimensions.region")).isEqualTo("GE");
        assertThat(termValue(filters, "dimensions.channel")).isEqualTo("shop");
        assertThat(termValue(filters, "withdrawn")).isEqualTo("false");
        assertThat(termsValues(filters, "knowledgeSpace")).containsExactly("private", "retail");
        assertThat(validityGroup(filters, "validFrom")).isNotNull();
        assertThat(validityGroup(filters, "validUntil")).isNotNull();
        JsonNode must = bool.path("must");
        assertThat(must).hasSize(1);
        JsonNode multiMatch = must.get(0).path("multi_match");
        assertThat(multiMatch.path("query").asText()).isEqualTo("A 套餐多少钱？");
        assertThat(multiMatch.path("fields").toString()).isEqualTo("[\"text\"]");
    }

    @Test
    void hybridKnnRequestDuplicatesFiltersAndUsesConfiguredKAndNumCandidates() {
        var query = new EvidenceQuery(
                new EvidenceQuery.Request("A 套餐多少钱？", dims(), AS_OF, 2),
                Set.of("retail", "private"));

        ObjectNode body = ElasticsearchQueryBuilder.knnSearchRequest(query,
                new float[]{0.25f, -0.5f}, 50, 120);

        assertThat(body.path("size").asInt()).isEqualTo(50);
        JsonNode knn = body.path("knn");
        assertThat(knn.path("field").asText()).isEqualTo("vector");
        assertThat(knn.path("query_vector")).hasSize(2);
        assertThat(knn.path("query_vector").get(0).floatValue()).isEqualTo(0.25f);
        assertThat(knn.path("query_vector").get(1).floatValue()).isEqualTo(-0.5f);
        assertThat(knn.path("k").asInt()).isEqualTo(50);
        assertThat(knn.path("num_candidates").asInt()).isEqualTo(120);
        JsonNode filters = knn.path("filter");
        assertThat(filters.isArray()).isTrue();
        assertThat(filters).hasSize(7);
        assertThat(termValue(filters, "dimensions.product")).isEqualTo("A");
        assertThat(termValue(filters, "dimensions.region")).isEqualTo("GE");
        assertThat(termValue(filters, "dimensions.channel")).isEqualTo("shop");
        assertThat(termValue(filters, "withdrawn")).isEqualTo("false");
        assertThat(termsValues(filters, "knowledgeSpace")).containsExactly("private", "retail");
        assertThat(validityGroup(filters, "validFrom")).isNotNull();
        assertThat(validityGroup(filters, "validUntil")).isNotNull();
    }

    @Test
    void hybridRequestsSupportGenericDimensionsAndFailClosedForEmptyGrants() {
        var generic = new EvidenceQuery(new EvidenceQuery.Request("餐费", java.util.Map.of(
                "city", "Tbilisi", "employeeLevel", "gold"), AS_OF, 2), Set.of("travel"));
        JsonNode bm25Filters = ElasticsearchQueryBuilder.bm25SearchRequest(generic, 50)
                .path("query").path("bool").path("filter");
        assertThat(termValue(bm25Filters, "dimensions.city")).isEqualTo("Tbilisi");
        assertThat(termValue(bm25Filters, "dimensions.employeeLevel")).isEqualTo("gold");
        JsonNode knnFilters = ElasticsearchQueryBuilder.knnSearchRequest(generic,
                new float[]{1f}, 50, 100).path("knn").path("filter");
        assertThat(termValue(knnFilters, "dimensions.city")).isEqualTo("Tbilisi");
        assertThat(termValue(knnFilters, "dimensions.employeeLevel")).isEqualTo("gold");

        var noGrants = new EvidenceQuery(
                new EvidenceQuery.Request("A 套餐多少钱？", dims(), AS_OF, 2),
                Set.of());
        assertThatThrownBy(() -> ElasticsearchQueryBuilder.bm25SearchRequest(noGrants, 50))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void liveDocumentIncludesVectorOnlyWhenProvidedAndTombstoneNeverDoes() {
        var hit = new EvidenceHit("chunk-1", 1, "catalog/A#chunk-1", "30 GEL",
                dims(), null, null, TrustLevel.OFFICIAL);
        var chunk = new IndexedChunk(hit, "retail");

        ObjectNode withoutVector = ElasticsearchQueryBuilder.liveDocument(chunk);
        assertThat(withoutVector.has("vector")).isFalse();

        ObjectNode withVector = ElasticsearchQueryBuilder.liveDocument(chunk,
                new float[]{0.5f, -1.25f});
        assertThat(withVector.path("vector")).hasSize(2);
        assertThat(withVector.path("vector").get(0).floatValue()).isEqualTo(0.5f);
        assertThat(withVector.path("vector").get(1).floatValue()).isEqualTo(-1.25f);

        ObjectNode tombstone = ElasticsearchQueryBuilder.tombstoneDocument("chunk-1", 2);
        assertThat(tombstone.has("vector")).isFalse();
    }

    private static Map<String, String> dims() {
        return Map.of("product", "A", "region", "GE", "channel", "shop");
    }

    private static String termValue(JsonNode filters, String field) {
        for (JsonNode filter : filters) {
            if (filter.has("term") && filter.path("term").has(field)) {
                return filter.path("term").path(field).asText();
            }
        }
        throw new AssertionError("Missing term filter for " + field);
    }

    private static List<String> termsValues(JsonNode filters, String field) {
        for (JsonNode filter : filters) {
            if (filter.has("terms") && filter.path("terms").has(field)) {
                List<String> values = new ArrayList<>();
                filter.path("terms").path(field).forEach(node -> values.add(node.asText()));
                return values;
            }
        }
        throw new AssertionError("Missing terms filter for " + field);
    }

    private static JsonNode validityGroup(JsonNode filters, String field) {
        for (JsonNode filter : filters) {
            if (!filter.has("bool")) {
                continue;
            }
            for (JsonNode should : filter.path("bool").path("should")) {
                if (should.path("range").has(field)) {
                    return filter;
                }
            }
        }
        throw new AssertionError("Missing validity group for " + field);
    }

    private static boolean existsField(JsonNode mustNot, String field) {
        for (JsonNode clause : mustNot) {
            if (clause.path("exists").path("field").asText().equals(field)) {
                return true;
            }
        }
        return false;
    }
}
