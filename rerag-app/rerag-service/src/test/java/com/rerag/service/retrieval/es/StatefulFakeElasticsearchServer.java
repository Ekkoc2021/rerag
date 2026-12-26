package com.rerag.service.retrieval.es;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Stateful loopback fake for the subset of the Elasticsearch REST API used by the adapter. It
 * supports index creation, mget with sequence metadata, optimistic-concurrency document PUT/bulk
 * writes and search evaluation of the adapter's filter query, so the shared backend contract can
 * run offline.
 */
final class StatefulFakeElasticsearchServer implements AutoCloseable {

    private record StoredDoc(JsonNode source, long seqNo, long primaryTerm) {
    }

    private record Response(int status, String body) {
    }

    private final HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, StoredDoc> docs = new HashMap<>();
    private long nextSeqNo;
    private boolean indexCreated;
    private String indexName;
    private JsonNode mapping;

    private StatefulFakeElasticsearchServer(HttpServer server) {
        this.server = server;
    }

    static StatefulFakeElasticsearchServer start() throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        StatefulFakeElasticsearchServer fake = new StatefulFakeElasticsearchServer(server);
        server.createContext("/", fake::handle);
        server.start();
        return fake;
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Response response;
        try {
            synchronized (this) {
                response = route(exchange, body);
            }
        } catch (RuntimeException failure) {
            response = new Response(500,
                    "{\"error\":{\"type\":\"fake_server_error\"}}");
        }
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }

    private Response route(HttpExchange exchange, String body) {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getRawPath();
        String[] parts = path.split("/");
        if (parts.length < 2 || parts[1].isBlank()) {
            return new Response(404, "{}");
        }
        String requestedIndex = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
        if (parts.length == 2) {
            if ("PUT".equals(method)) {
                if (indexCreated) {
                    return error(400, "resource_already_exists_exception");
                }
                indexCreated = true;
                indexName = requestedIndex;
                mapping = json(body).path("mappings").deepCopy();
                return new Response(200, "{\"acknowledged\":true}");
            }
            if ("DELETE".equals(method)) {
                docs.clear();
                indexCreated = false;
                mapping = null;
                return new Response(200, "{\"acknowledged\":true}");
            }
            return new Response(405, "{}");
        }
        String action = parts[2];
        if ("GET".equals(method) && "_mapping".equals(action) && parts.length == 3) {
            if (!indexCreated) {
                return error(404, "index_not_found_exception");
            }
            ObjectNode root = mapper.createObjectNode();
            ObjectNode indexNode = root.putObject(indexName);
            indexNode.set("mappings", mapping == null
                    ? mapper.createObjectNode() : mapping.deepCopy());
            return new Response(200, root.toString());
        }
        if ("POST".equals(method) && "_search".equals(action) && parts.length == 3) {
            return search(json(body));
        }
        if ("POST".equals(method) && "_mget".equals(action) && parts.length == 3) {
            return mget(json(body));
        }
        if ("POST".equals(method) && "_bulk".equals(action) && parts.length == 3) {
            return bulk(body);
        }
        if ("POST".equals(method) && "_refresh".equals(action) && parts.length == 3) {
            return new Response(200, "{}");
        }
        if ("PUT".equals(method) && "_doc".equals(action) && parts.length == 4) {
            String id = URLDecoder.decode(parts[3], StandardCharsets.UTF_8);
            return putDocument(id, json(body), parseQuery(
                    exchange.getRequestURI().getRawQuery()));
        }
        return new Response(404, "{}");
    }

    private Response search(JsonNode request) {
        List<Map.Entry<String, StoredDoc>> matches = new ArrayList<>();
        for (Map.Entry<String, StoredDoc> entry : docs.entrySet()) {
            if (matchesQuery(entry.getValue().source(), request)) {
                matches.add(entry);
            }
        }
        matches.sort(Comparator.comparing(Map.Entry::getKey));
        int size = request.path("size").asInt(10);
        ArrayNode hits = mapper.createArrayNode();
        for (int index = 0; index < matches.size() && index < size; index++) {
            Map.Entry<String, StoredDoc> match = matches.get(index);
            ObjectNode hit = hits.addObject();
            hit.put("_index", indexName);
            hit.put("_id", match.getKey());
            hit.set("_source", match.getValue().source().deepCopy());
        }
        ObjectNode root = mapper.createObjectNode();
        root.putObject("hits").set("hits", hits);
        return new Response(200, root.toString());
    }

    private Response mget(JsonNode request) {
        ArrayNode responseDocs = mapper.createArrayNode();
        for (JsonNode idNode : request.path("ids")) {
            String id = idNode.asText();
            ObjectNode doc = responseDocs.addObject();
            doc.put("_index", indexName);
            doc.put("_id", id);
            StoredDoc stored = docs.get(id);
            if (stored == null) {
                doc.put("found", false);
            } else {
                doc.put("found", true);
                doc.put("_seq_no", stored.seqNo());
                doc.put("_primary_term", stored.primaryTerm());
                doc.set("_source", stored.source().deepCopy());
            }
        }
        ObjectNode root = mapper.createObjectNode();
        root.set("docs", responseDocs);
        return new Response(200, root.toString());
    }

    private Response putDocument(String id, JsonNode source, Map<String, String> query) {
        StoredDoc existing = docs.get(id);
        if (existing != null && (query.containsKey("if_seq_no")
                || query.containsKey("if_primary_term"))) {
            Long expectedSeq = parseLong(query.get("if_seq_no"));
            Long expectedTerm = parseLong(query.get("if_primary_term"));
            if (expectedSeq == null || expectedTerm == null
                    || expectedSeq != existing.seqNo()
                    || expectedTerm != existing.primaryTerm()) {
                return error(409, "version_conflict_engine_exception");
            }
        }
        long seqNo = nextSeqNo++;
        docs.put(id, new StoredDoc(source.deepCopy(), seqNo, 1L));
        return new Response(existing == null ? 201 : 200,
                existing == null ? "{\"result\":\"created\"}" : "{\"result\":\"updated\"}");
    }

    private Response bulk(String body) {
        String[] lines = body.split("\n");
        ArrayNode items = mapper.createArrayNode();
        boolean errors = false;
        for (int index = 0; index + 1 < lines.length; index += 2) {
            JsonNode action = json(lines[index]).path("index");
            String id = action.path("_id").asText();
            JsonNode source = json(lines[index + 1]);
            StoredDoc existing = docs.get(id);
            boolean conflict = false;
            if (existing != null && action.has("if_seq_no") && action.has("if_primary_term")) {
                if (action.path("if_seq_no").asLong() != existing.seqNo()
                        || action.path("if_primary_term").asLong() != existing.primaryTerm()) {
                    conflict = true;
                }
            }
            ObjectNode item = items.addObject().putObject("index");
            item.put("_index", indexName);
            item.put("_id", id);
            if (conflict) {
                errors = true;
                item.put("status", 409);
                item.putObject("error").put("type", "version_conflict_engine_exception");
            } else {
                long seqNo = nextSeqNo++;
                docs.put(id, new StoredDoc(source.deepCopy(), seqNo, 1L));
                item.put("status", existing == null ? 201 : 200);
                item.put("result", existing == null ? "created" : "updated");
            }
        }
        ObjectNode root = mapper.createObjectNode();
        root.put("took", 1);
        root.put("errors", errors);
        root.set("items", items);
        return new Response(200, root.toString());
    }

    private boolean matchesQuery(JsonNode source, JsonNode request) {
        JsonNode filters = request.path("query").path("bool").path("filter");
        if (!filters.isArray()) {
            return true;
        }
        for (JsonNode filter : filters) {
            if (!matchesClause(source, filter)) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesClause(JsonNode source, JsonNode clause) {
        if (clause.has("prefix")) {
            JsonNode prefix = clause.get("prefix");
            if (prefix.size() != 1 || !prefix.path("chunkId").isTextual()) {
                throw new IllegalArgumentException("Unsupported document prefix");
            }
            return source.path("chunkId").isTextual()
                    && source.path("chunkId").asText().startsWith(prefix.path("chunkId").asText());
        }
        if (clause.has("term")) {
            return matchesTerm(source, clause.get("term"));
        }
        if (clause.has("terms")) {
            return matchesTerms(source, clause.get("terms"));
        }
        if (clause.has("exists")) {
            JsonNode value = resolveField(source, clause.path("exists").path("field").asText());
            return value != null && !value.isNull();
        }
        if (clause.has("range")) {
            return matchesRange(source, clause.get("range"));
        }
        if (clause.has("bool")) {
            return matchesBool(source, clause.get("bool"));
        }
        throw new IllegalArgumentException("Unsupported fake query clause: " + clause);
    }

    private boolean matchesTerm(JsonNode source, JsonNode term) {
        Iterator<Map.Entry<String, JsonNode>> fields = term.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode expected = field.getValue().isObject() && field.getValue().has("value")
                    ? field.getValue().get("value") : field.getValue();
            JsonNode actual = resolveField(source, field.getKey());
            if (actual == null || actual.isNull()) {
                return false;
            }
            if (expected.isBoolean()) {
                if (actual.asBoolean() != expected.asBoolean()) {
                    return false;
                }
            } else if (!actual.asText().equals(expected.asText())) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesTerms(JsonNode source, JsonNode terms) {
        Iterator<Map.Entry<String, JsonNode>> fields = terms.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode actual = resolveField(source, field.getKey());
            if (actual == null || actual.isNull()) {
                return false;
            }
            boolean found = false;
            for (JsonNode expected : field.getValue()) {
                if (actual.asText().equals(expected.asText())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /** Resolves a top-level field or a dotted path into an object such as {@code dimensions.city}. */
    private static JsonNode resolveField(JsonNode source, String field) {
        if (source.has(field)) {
            return source.get(field);
        }
        JsonNode current = source;
        for (String part : field.split("\\.")) {
            if (current == null || !current.isObject()) {
                return null;
            }
            current = current.get(part);
        }
        return current;
    }

    private boolean matchesRange(JsonNode source, JsonNode range) {
        Iterator<Map.Entry<String, JsonNode>> fields = range.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            Instant actual = parseInstant(resolveField(source, field.getKey()));
            if (actual == null) {
                return false;
            }
            Iterator<Map.Entry<String, JsonNode>> bounds = field.getValue().fields();
            while (bounds.hasNext()) {
                Map.Entry<String, JsonNode> boundEntry = bounds.next();
                Instant bound = parseInstant(boundEntry.getValue());
                int comparison = actual.compareTo(bound);
                boolean satisfied = switch (boundEntry.getKey()) {
                    case "lte" -> comparison <= 0;
                    case "lt" -> comparison < 0;
                    case "gte" -> comparison >= 0;
                    case "gt" -> comparison > 0;
                    default -> throw new IllegalArgumentException(
                            "Unsupported range operator: " + boundEntry.getKey());
                };
                if (!satisfied) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean matchesBool(JsonNode source, JsonNode bool) {
        if (bool.has("must_not")) {
            for (JsonNode clause : bool.get("must_not")) {
                if (matchesClause(source, clause)) {
                    return false;
                }
            }
        }
        if (bool.has("should")) {
            int minimum = bool.path("minimum_should_match").asInt(1);
            int matched = 0;
            for (JsonNode clause : bool.get("should")) {
                if (matchesClause(source, clause)) {
                    matched++;
                }
            }
            if (matched < minimum) {
                return false;
            }
        }
        if (bool.has("filter")) {
            for (JsonNode clause : bool.get("filter")) {
                if (!matchesClause(source, clause)) {
                    return false;
                }
            }
        }
        if (bool.has("must")) {
            for (JsonNode clause : bool.get("must")) {
                if (!matchesClause(source, clause)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Instant parseInstant(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return Instant.ofEpochMilli(node.asLong());
        }
        if (node.isTextual()) {
            return Instant.parse(node.asText());
        }
        throw new IllegalArgumentException("Unsupported date value: " + node);
    }

    private Response error(int status, String type) {
        ObjectNode root = mapper.createObjectNode();
        root.putObject("error").put("type", type);
        root.put("status", status);
        return new Response(status, root.toString());
    }

    private JsonNode json(String text) {
        try {
            return mapper.readTree(text);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Invalid JSON in fake request", failure);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> values = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return values;
        }
        for (String pair : rawQuery.split("&")) {
            int separator = pair.indexOf('=');
            if (separator > 0) {
                values.put(URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
            }
        }
        return values;
    }

    private static Long parseLong(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            return null;
        }
    }
}
