package com.rerag.service.retrieval.es;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Builds Elasticsearch request documents for the evidence index. All applicability filters are
 * placed in the query before {@code size} is applied, and exact/lookup searches are ordered
 * deterministically by {@code chunkId}. Validity is half-open: {@code validFrom <= asOf} and
 * {@code validUntil > asOf}, with missing bounds treated as unbounded.
 *
 * <p>When hybrid retrieval is enabled searches are split into a BM25 leg (filters plus a
 * {@code multi_match} on {@code text}) and an optional kNN leg whose filters are embedded inside
 * the {@code knn} clause. Both legs share the same applicability filters.
 */
final class ElasticsearchQueryBuilder {
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private ElasticsearchQueryBuilder() {
    }

    /**
     * Validates the query before any backend or model call. Dimensions are generic; an empty map
     * applies no dimension filter (documented and validated at the API conversion layer).
     */
    static void validateSearchable(EvidenceQuery query) {
        Objects.requireNonNull(query, "query");
    }

    /** Returns an empty optional for an empty grant set, which fails closed without a search. */
    static Optional<ObjectNode> searchRequest(EvidenceQuery query) {
        validateSearchable(query);
        if (query.grantedSpaces().isEmpty()) {
            return Optional.empty();
        }

        ObjectNode root = NODES.objectNode();
        ObjectNode bool = root.putObject("query").putObject("bool");
        bool.set("filter", filterClauses(query));
        ObjectNode sortItem = root.putArray("sort").addObject();
        sortItem.putObject("chunkId").put("order", "asc");
        root.put("size", query.request().limit());
        return Optional.of(root);
    }

    /** BM25 leg: the shared applicability filters plus a multi-match on the chunk text. */
    static ObjectNode bm25SearchRequest(EvidenceQuery query, int candidates) {
        requireHybridQuery(query);
        ObjectNode root = NODES.objectNode();
        root.put("size", candidates);
        ObjectNode bool = root.putObject("query").putObject("bool");
        bool.set("filter", filterClauses(query));
        ObjectNode multiMatch = bool.putArray("must").addObject().putObject("multi_match");
        multiMatch.put("query", query.request().question());
        var fields = multiMatch.putArray("fields").add("text");
        if (query.useHeadings()) {
            fields.add("sourceAnchor.heading^1.8");
            multiMatch.put("tie_breaker", 0.3);
        }
        return root;
    }

    /** Vector leg: kNN over the dense vector field with the same filters inside the knn clause. */
    static ObjectNode knnSearchRequest(EvidenceQuery query, float[] queryVector, int k,
                                       int numCandidates) {
        requireHybridQuery(query);
        Objects.requireNonNull(queryVector, "queryVector");
        ObjectNode root = NODES.objectNode();
        root.put("size", k);
        ObjectNode knn = root.putObject("knn");
        knn.put("field", "vector");
        ArrayNode vector = knn.putArray("query_vector");
        for (float value : queryVector) {
            vector.add(value);
        }
        knn.put("k", k);
        knn.put("num_candidates", numCandidates);
        knn.set("filter", filterClauses(query));
        return root;
    }

    private static void requireHybridQuery(EvidenceQuery query) {
        validateSearchable(query);
        if (query.grantedSpaces().isEmpty()) {
            throw new IllegalStateException(
                    "Hybrid search requires at least one granted knowledge space");
        }
        String question = query.request().question();
        // EvidenceQuery.Request rejects blank questions at construction; defensive guard only.
        if (question.isBlank()) {
            throw new IllegalStateException("Hybrid search requires a non-blank question");
        }
    }

    private static ArrayNode filterClauses(EvidenceQuery query) {
        EvidenceQuery.Request request = query.request();
        String asOf = request.asOf().toString();
        ArrayNode filters = NODES.arrayNode();
        // Dimension keys are validated by Dimensions ([a-z][a-z0-9_]{0,63}), so the dotted
        // flattened path is safe to build dynamically. Sorted iteration keeps JSON deterministic.
        for (java.util.Map.Entry<String, String> dimension
                : request.dimensions().entrySet()) {
            filters.add(term("dimensions." + dimension.getKey(), dimension.getValue()));
        }
        filters.add(terms("knowledgeSpace", query.grantedSpaces().stream()
                .sorted(Comparator.naturalOrder()).toList()));
        if (query.documentId() != null) {
            filters.addObject().putObject("prefix").put("chunkId", query.documentId() + ":");
        }
        filters.add(term("withdrawn", false));
        // 半开有效期 [validFrom, validUntil)：起点用 lte（含边界），终点用 gt（不含边界）。
        // 每个边界单独成组，是为了让“字段缺失（无界）”也能通过，见 validityGroup。
        filters.add(validityGroup("validFrom", "lte", asOf));
        filters.add(validityGroup("validUntil", "gt", asOf));
        return filters;
    }

    static ObjectNode liveDocument(IndexedChunk chunk) {
        return liveDocument(chunk, null);
    }

    static ObjectNode liveDocument(IndexedChunk chunk, float[] vector) {
        EvidenceHit hit = chunk.hit();
        ObjectNode source = NODES.objectNode();
        source.put("chunkId", hit.chunkId());
        source.put("documentVersion", hit.documentVersion());
        source.put("sourceAnchor", hit.sourceAnchor());
        source.put("text", hit.text());
        ObjectNode dimensions = source.putObject("dimensions");
        hit.dimensions().forEach(dimensions::put);
        if (hit.validFrom() != null) {
            source.put("validFrom", hit.validFrom().toString());
        }
        if (hit.validUntil() != null) {
            source.put("validUntil", hit.validUntil().toString());
        }
        source.put("trust", hit.trust().name());
        source.put("knowledgeSpace", chunk.space());
        source.put("withdrawn", false);
        if (vector != null) {
            ArrayNode values = source.putArray("vector");
            for (float value : vector) {
                values.add(value);
            }
        }
        return source;
    }

    static ObjectNode tombstoneDocument(String chunkId, long documentVersion) {
        ObjectNode source = NODES.objectNode();
        source.put("chunkId", chunkId);
        source.put("documentVersion", documentVersion);
        source.put("withdrawn", true);
        return source;
    }

    static ObjectNode mgetRequest(List<String> ids) {
        ObjectNode root = NODES.objectNode();
        ArrayNode array = root.putArray("ids");
        ids.forEach(array::add);
        return root;
    }

    static ObjectNode bulkAction(String index, String chunkId, Long ifSeqNo,
                                 Long ifPrimaryTerm) {
        ObjectNode action = NODES.objectNode();
        ObjectNode indexAction = action.putObject("index");
        indexAction.put("_index", index);
        indexAction.put("_id", chunkId);
        if (ifSeqNo != null && ifPrimaryTerm != null) {
            indexAction.put("if_seq_no", ifSeqNo);
            indexAction.put("if_primary_term", ifPrimaryTerm);
        }
        return action;
    }

    static ObjectNode indexMapping() {
        return indexMapping(false, ElasticsearchProperties.DEFAULT_EMBEDDING_DIMENSIONS);
    }

    static ObjectNode indexMapping(boolean hybridEnabled, int embeddingDimensions) {
        if (embeddingDimensions <= 0) {
            throw new IllegalArgumentException("embeddingDimensions must be positive");
        }
        ObjectNode root = NODES.objectNode();
        ObjectNode properties = root.putObject("mappings").putObject("properties");
        properties.putObject("chunkId").put("type", "keyword");
        properties.putObject("documentVersion").put("type", "long");
        properties.putObject("sourceAnchor").put("type", "keyword")
                .putObject("fields").putObject("heading").put("type", "text");
        properties.putObject("text").put("type", "text");
        // dimensions 使用 flattened 而不是固定字段：键名由各知识空间 schema 动态声明，无法在建模时穷举。
        // flattened 允许写入任意字符串键，并支持查询时按 "dimensions.<key>" 做精确 term 过滤。
        properties.putObject("dimensions").put("type", "flattened");
        properties.putObject("validFrom").put("type", "date_nanos")
                .put("format", "strict_date_optional_time_nanos");
        properties.putObject("validUntil").put("type", "date_nanos")
                .put("format", "strict_date_optional_time_nanos");
        properties.putObject("trust").put("type", "keyword");
        properties.putObject("knowledgeSpace").put("type", "keyword");
        properties.putObject("withdrawn").put("type", "boolean");
        if (hybridEnabled) {
            properties.putObject("vector")
                    .put("type", "dense_vector")
                    .put("dims", embeddingDimensions)
                    .put("similarity", "cosine");
        }
        return root;
    }

    private static ObjectNode term(String field, String value) {
        ObjectNode node = NODES.objectNode();
        node.putObject("term").put(field, value);
        return node;
    }

    private static ObjectNode term(String field, boolean value) {
        ObjectNode node = NODES.objectNode();
        node.putObject("term").put(field, value);
        return node;
    }

    private static ObjectNode terms(String field, List<String> values) {
        ObjectNode node = NODES.objectNode();
        ArrayNode array = node.putObject("terms").putArray(field);
        values.forEach(array::add);
        return node;
    }

    /**
     * 构造单个有效期边界的 OR 组：{@code range(field op asOf)} 或者 {@code must_not exists(field)}。
     *
     * <p>文档缺少 validFrom/validUntil 表示该方向无界，但 ES 的 range 查询不会匹配“字段不存在”的文档；
     * 若只用 range，会把没有设置有效期的证据错误地过滤掉。因此这里用 minimum_should_match=1 的两个分支：
     * 有界且满足比较，或者该字段压根不存在。must_not exists 在外层 filter 布尔上下文中依然按 AND 生效。
     */
    private static ObjectNode validityGroup(String field, String operator, String asOfIso) {
        ObjectNode range = NODES.objectNode();
        range.putObject("range").putObject(field).put(operator, asOfIso);

        // 字段不存在：无边界，总是视为满足该方向的有效期约束。
        ObjectNode missing = NODES.objectNode();
        ArrayNode mustNot = missing.putObject("bool").putArray("must_not");
        mustNot.addObject().putObject("exists").put("field", field);

        ObjectNode group = NODES.objectNode();
        ObjectNode bool = group.putObject("bool");
        ArrayNode should = bool.putArray("should");
        should.add(range);
        should.add(missing);
        bool.put("minimum_should_match", 1);
        return group;
    }
}
