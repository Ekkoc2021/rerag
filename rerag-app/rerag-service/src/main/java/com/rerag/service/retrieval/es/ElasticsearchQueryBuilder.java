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
 * placed in the query before {@code size} is applied, and results are ordered deterministically by
 * {@code chunkId}. Validity is half-open: {@code validFrom <= asOf} and {@code validUntil > asOf},
 * with missing bounds treated as unbounded.
 */
final class ElasticsearchQueryBuilder {
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private ElasticsearchQueryBuilder() {
    }

    /** Returns an empty optional for an empty grant set, which fails closed without a search. */
    static Optional<ObjectNode> searchRequest(EvidenceQuery query) {
        Objects.requireNonNull(query, "query");
        EvidenceQuery.Request request = query.request();
        if (request.productCode() == null) {
            throw new UnsupportedOperationException(
                    "The Elasticsearch index requires an exact product code");
        }
        if (query.grantedSpaces().isEmpty()) {
            return Optional.empty();
        }

        String asOf = request.asOf().toString();
        ArrayNode filters = NODES.arrayNode();
        filters.add(term("productCode", request.productCode()));
        filters.add(term("region", request.region()));
        filters.add(term("channel", request.channel()));
        filters.add(terms("knowledgeSpace", query.grantedSpaces().stream()
                .sorted(Comparator.naturalOrder()).toList()));
        filters.add(term("withdrawn", false));
        filters.add(validityGroup("validFrom", "lte", asOf));
        filters.add(validityGroup("validUntil", "gt", asOf));

        ObjectNode root = NODES.objectNode();
        ObjectNode bool = root.putObject("query").putObject("bool");
        bool.set("filter", filters);
        ObjectNode sortItem = root.putArray("sort").addObject();
        sortItem.putObject("chunkId").put("order", "asc");
        root.put("size", request.limit());
        return Optional.of(root);
    }

    static ObjectNode liveDocument(IndexedChunk chunk) {
        EvidenceHit hit = chunk.hit();
        ObjectNode source = NODES.objectNode();
        source.put("chunkId", hit.chunkId());
        source.put("documentVersion", hit.documentVersion());
        source.put("sourceAnchor", hit.sourceAnchor());
        source.put("text", hit.text());
        source.put("productCode", hit.productCode());
        source.put("region", hit.region());
        source.put("channel", hit.channel());
        if (hit.validFrom() != null) {
            source.put("validFrom", hit.validFrom().toString());
        }
        if (hit.validUntil() != null) {
            source.put("validUntil", hit.validUntil().toString());
        }
        source.put("trust", hit.trust().name());
        source.put("knowledgeSpace", chunk.space());
        source.put("withdrawn", false);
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
        ObjectNode root = NODES.objectNode();
        ObjectNode properties = root.putObject("mappings").putObject("properties");
        properties.putObject("chunkId").put("type", "keyword");
        properties.putObject("documentVersion").put("type", "long");
        properties.putObject("sourceAnchor").put("type", "keyword");
        properties.putObject("text").put("type", "text");
        properties.putObject("productCode").put("type", "keyword");
        properties.putObject("region").put("type", "keyword");
        properties.putObject("channel").put("type", "keyword");
        properties.putObject("validFrom").put("type", "date_nanos")
                .put("format", "strict_date_optional_time_nanos");
        properties.putObject("validUntil").put("type", "date_nanos")
                .put("format", "strict_date_optional_time_nanos");
        properties.putObject("trust").put("type", "keyword");
        properties.putObject("knowledgeSpace").put("type", "keyword");
        properties.putObject("withdrawn").put("type", "boolean");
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

    private static ObjectNode validityGroup(String field, String operator, String asOfIso) {
        ObjectNode range = NODES.objectNode();
        range.putObject("range").putObject(field).put(operator, asOfIso);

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
