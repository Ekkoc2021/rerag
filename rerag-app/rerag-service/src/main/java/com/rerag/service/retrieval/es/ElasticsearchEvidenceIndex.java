package com.rerag.service.retrieval.es;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Elasticsearch adapter for both retrieval ports. Documents are keyed by {@code chunkId};
 * withdrawals are stored as tombstones carrying the highest withdrawn version so replays cannot
 * resurrect withdrawn evidence. Search applies all authorization and applicability filters inside
 * one query before applying the candidate limit, ordered by {@code chunkId}. An empty grant set is
 * fail-closed and returns an empty list without issuing a search request, while a null product
 * code is rejected as unsupported free-text before any HTTP call.
 *
 * <p>Writes use Elasticsearch optimistic concurrency: mget supplies {@code _seq_no} and
 * {@code _primary_term}, existing document PUT/bulk writes carry {@code if_seq_no} and
 * {@code if_primary_term} (new documents omit them). A 409 or
 * {@code version_conflict_engine_exception} triggers a fresh mget and re-evaluation, with at most
 * {@value #MAX_WRITE_ATTEMPTS} attempts before failing as
 * {@link RetrievalUnavailableException}. The adapter performs exact applicability matching;
 * free-text or semantic scoring is not used yet. Writes use the default Elasticsearch refresh
 * behavior (no refresh tuning), and {@link #publishVersion(List)} uses the bulk API: validation
 * happens before any write, but a bulk request is not transactional, so a transport or partial
 * bulk failure is reported as a typed failure after some writes may already have been applied.
 */
public final class ElasticsearchEvidenceIndex
        implements EvidenceRetriever, ChunkIndexWriter, RetrievalSourceAware {

    private static final String JSON = "application/json";
    private static final String NDJSON = "application/x-ndjson";
    private static final int MAX_WRITE_ATTEMPTS = 3;

    private final ElasticsearchClient client;

    public ElasticsearchEvidenceIndex(ElasticsearchProperties properties) {
        this(new ElasticsearchClient(properties));
    }

    ElasticsearchEvidenceIndex(ElasticsearchClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /** Creates the index mapping if needed; subsequent operations do this lazily once. */
    public void ensureIndex() {
        client.ensureIndex();
    }

    @Override
    public Object retrievalSource() {
        return client;
    }

    @Override
    public List<EvidenceHit> search(EvidenceQuery query) {
        Optional<ObjectNode> request = ElasticsearchQueryBuilder.searchRequest(query);
        if (request.isEmpty()) {
            return List.of();
        }
        client.ensureIndex();
        JsonNode response = client.sendForJson("POST", "/" + client.indexPath() + "/_search",
                client.writeJson(request.get()), JSON, "search");
        return parseSearchHits(response);
    }

    @Override
    public UpsertOutcome upsert(IndexedChunk chunk) {
        Objects.requireNonNull(chunk, "chunk");
        EvidenceHit hit = chunk.hit();
        String chunkId = hit.chunkId();
        long version = hit.documentVersion();
        client.ensureIndex();
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            StoredEntry previous = fetchCurrent(List.of(chunkId)).get(chunkId);
            if (previous == null) {
                HttpResponse<String> response = putLive(chunk, null);
                if (isSuccess(response)) {
                    return UpsertOutcome.CREATED;
                }
                if (client.isVersionConflict(response)) {
                    continue;
                }
                throw client.failure(response, "index document");
            }
            if (version > previous.version()) {
                HttpResponse<String> response = putLive(chunk, previous);
                if (isSuccess(response)) {
                    return UpsertOutcome.REPLACED;
                }
                if (client.isVersionConflict(response)) {
                    continue;
                }
                throw client.failure(response, "index document");
            }
            if (version == previous.version() && previous.chunk() != null
                    && !previous.chunk().equals(chunk)) {
                throw new IllegalArgumentException(
                        "Conflicting evidence for " + chunkId + " version " + version);
            }
            return UpsertOutcome.UNCHANGED;
        }
        throw conflictExhausted("upsert", chunkId);
    }

    @Override
    public void publishVersion(List<IndexedChunk> chunks) {
        Objects.requireNonNull(chunks, "chunks");
        if (chunks.isEmpty()) {
            return;
        }
        long version = validateBatch(chunks);
        client.ensureIndex();
        List<String> ids = chunks.stream().map(chunk -> chunk.hit().chunkId()).toList();
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            Map<String, StoredEntry> current = fetchCurrent(ids);
            List<PlannedWrite> planned = new ArrayList<>();
            for (IndexedChunk chunk : chunks) {
                String chunkId = chunk.hit().chunkId();
                StoredEntry previous = current.get(chunkId);
                if (planChunk(chunk, version, previous)) {
                    planned.add(new PlannedWrite(chunk, previous));
                }
            }
            if (planned.isEmpty()) {
                return;
            }
            if (writeBulk(planned)) {
                return;
            }
        }
        throw conflictExhausted("publish version", "batch");
    }

    @Override
    public void withdraw(String chunkId, long documentVersion) {
        requireText(chunkId, "chunkId");
        requirePositive(documentVersion, "documentVersion");
        client.ensureIndex();
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            StoredEntry previous = fetchCurrent(List.of(chunkId)).get(chunkId);
            if (previous != null && documentVersion < previous.version()) {
                return;
            }
            String body = client.writeJson(
                    ElasticsearchQueryBuilder.tombstoneDocument(chunkId, documentVersion));
            HttpResponse<String> response = client.sendRaw("PUT", docPath(chunkId, previous),
                    body, JSON, "withdraw document");
            if (isSuccess(response)) {
                return;
            }
            if (client.isVersionConflict(response)) {
                continue;
            }
            throw client.failure(response, "withdraw document");
        }
        throw conflictExhausted("withdraw", chunkId);
    }

    private static long validateBatch(List<IndexedChunk> chunks) {
        Set<String> seen = new HashSet<>();
        long version = 0;
        for (int index = 0; index < chunks.size(); index++) {
            IndexedChunk chunk = chunks.get(index);
            if (chunk == null) {
                throw new IllegalArgumentException("chunks must not contain null");
            }
            if (index == 0) {
                version = chunk.hit().documentVersion();
            } else if (chunk.hit().documentVersion() != version) {
                throw new IllegalArgumentException("A version publish must contain one version");
            }
            if (!seen.add(chunk.hit().chunkId())) {
                throw new IllegalArgumentException("Duplicate chunk id: " + chunk.hit().chunkId());
            }
        }
        return version;
    }

    private static boolean planChunk(IndexedChunk chunk, long version, StoredEntry previous) {
        String chunkId = chunk.hit().chunkId();
        if (previous == null) {
            return true;
        }
        if (previous.chunk() == null) {
            if (version <= previous.version()) {
                throw new IllegalArgumentException("Withdrawn chunk " + chunkId
                        + " can only be republished at a higher version");
            }
            return true;
        }
        if (version > previous.version()) {
            return true;
        }
        if (version == previous.version() && !previous.chunk().equals(chunk)) {
            throw new IllegalArgumentException(
                    "Conflicting evidence for " + chunkId + " version " + version);
        }
        return false;
    }

    private HttpResponse<String> putLive(IndexedChunk chunk, StoredEntry previous) {
        String chunkId = chunk.hit().chunkId();
        String body = client.writeJson(ElasticsearchQueryBuilder.liveDocument(chunk));
        return client.sendRaw("PUT", docPath(chunkId, previous), body, JSON, "index document");
    }

    private String docPath(String chunkId, StoredEntry previous) {
        String path = "/" + client.indexPath() + "/_doc/"
                + ElasticsearchClient.encodeSegment(chunkId);
        if (previous != null) {
            path += "?if_seq_no=" + previous.seqNo()
                    + "&if_primary_term=" + previous.primaryTerm();
        }
        return path;
    }

    private boolean writeBulk(List<PlannedWrite> planned) {
        StringBuilder body = new StringBuilder();
        for (PlannedWrite write : planned) {
            String chunkId = write.chunk().hit().chunkId();
            StoredEntry previous = write.previous();
            Long seqNo = previous == null ? null : previous.seqNo();
            Long primaryTerm = previous == null ? null : previous.primaryTerm();
            body.append(client.writeJson(ElasticsearchQueryBuilder.bulkAction(
                    client.index(), chunkId, seqNo, primaryTerm))).append('\n');
            body.append(client.writeJson(
                    ElasticsearchQueryBuilder.liveDocument(write.chunk()))).append('\n');
        }
        HttpResponse<String> response = client.sendRaw("POST",
                "/" + client.indexPath() + "/_bulk", body.toString(), NDJSON, "bulk write");
        if (!isSuccess(response)) {
            if (client.isVersionConflict(response)) {
                return false;
            }
            throw client.failure(response, "bulk write");
        }
        return checkBulkResponse(client.parseJson(response.body(), "bulk write"));
    }

    private static boolean checkBulkResponse(JsonNode response) {
        boolean errors = response.path("errors").asBoolean(false);
        JsonNode items = response.get("items");
        List<String> conflicts = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                JsonNode result = item.path("index");
                int status = result.path("status").asInt(0);
                if (status >= 200 && status < 300 && !result.has("error")) {
                    continue;
                }
                String id = result.path("_id").asText("unknown");
                boolean conflict = status == 409 || ElasticsearchClient.errorTypeMatches(
                        result.path("error"), "version_conflict_engine_exception");
                if (conflict) {
                    conflicts.add(id);
                } else {
                    failures.add(id + " (HTTP " + status + ")");
                }
            }
        }
        if (!failures.isEmpty()) {
            List<String> all = new ArrayList<>(failures);
            conflicts.forEach(id -> all.add(id + " (version conflict)"));
            throw new RetrievalUnavailableException(
                    "Elasticsearch bulk write partially failed for " + String.join(", ", all),
                    null);
        }
        if (!conflicts.isEmpty()) {
            return false;
        }
        if (errors) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch bulk write partially failed for unknown items", null);
        }
        return true;
    }

    private Map<String, StoredEntry> fetchCurrent(List<String> ids) {
        ObjectNode request = ElasticsearchQueryBuilder.mgetRequest(ids);
        JsonNode response = client.sendForJson("POST", "/" + client.indexPath() + "/_mget",
                client.writeJson(request), JSON, "mget");
        JsonNode docs = response.get("docs");
        if (docs == null || !docs.isArray()) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch mget response is missing docs", null);
        }
        Map<String, StoredEntry> entries = new HashMap<>();
        Set<String> returned = new HashSet<>();
        for (JsonNode doc : docs) {
            String id = doc.path("_id").asText(null);
            if (id == null || id.isBlank()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch mget response contains a document without _id", null);
            }
            if (doc.has("error") && !doc.get("error").isNull()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch mget returned an error for document " + id, null);
            }
            returned.add(id);
            if (!doc.path("found").asBoolean(false)) {
                continue;
            }
            JsonNode source = doc.get("_source");
            if (source == null || !source.isObject()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch mget response contains a document without _source", null);
            }
            JsonNode seqNode = doc.get("_seq_no");
            JsonNode termNode = doc.get("_primary_term");
            if (seqNode == null || !seqNode.isNumber() || termNode == null
                    || !termNode.isNumber()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch mget response is missing concurrency metadata", null);
            }
            long seqNo = seqNode.asLong();
            long primaryTerm = termNode.asLong();
            if (seqNo < 0 || primaryTerm <= 0) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch mget response has invalid concurrency metadata", null);
            }
            entries.put(id, parseStored(source, id, seqNo, primaryTerm));
        }
        if (!returned.containsAll(ids)) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch mget response did not return every requested document", null);
        }
        return entries;
    }

    private List<EvidenceHit> parseSearchHits(JsonNode response) {
        JsonNode hitsNode = response.path("hits").path("hits");
        if (!hitsNode.isArray()) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch search response is missing hits", null);
        }
        List<EvidenceHit> hits = new ArrayList<>();
        for (JsonNode hitNode : hitsNode) {
            JsonNode source = hitNode.get("_source");
            if (source == null || !source.isObject()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch search response hit is missing _source", null);
            }
            StoredEntry entry = parseStored(source, hitNode.path("_id").asText(null), null, null);
            if (entry.chunk() != null) {
                hits.add(entry.chunk().hit());
            }
        }
        return List.copyOf(hits);
    }

    private static StoredEntry parseStored(JsonNode source, String fallbackId, Long seqNo,
                                           Long primaryTerm) {
        try {
            String chunkId = textOrNull(source.get("chunkId"));
            if (chunkId == null) {
                chunkId = fallbackId;
            }
            if (chunkId == null || chunkId.isBlank()) {
                throw new IllegalArgumentException("missing chunkId");
            }
            JsonNode versionNode = source.get("documentVersion");
            if (versionNode == null || !versionNode.isNumber()) {
                throw new IllegalArgumentException("missing documentVersion");
            }
            long version = versionNode.asLong();
            if (version <= 0) {
                throw new IllegalArgumentException("documentVersion must be positive");
            }
            boolean withdrawn = source.path("withdrawn").asBoolean(false);
            if (withdrawn) {
                return new StoredEntry(version, null, seqNo, primaryTerm);
            }
            String sourceAnchor = requiredText(source, "sourceAnchor");
            String text = requiredText(source, "text");
            String productCode = requiredText(source, "productCode");
            String region = requiredText(source, "region");
            String channel = requiredText(source, "channel");
            String trustValue = requiredText(source, "trust");
            String space = requiredText(source, "knowledgeSpace");
            Instant validFrom = parseInstant(source.get("validFrom"));
            Instant validUntil = parseInstant(source.get("validUntil"));
            EvidenceHit hit = new EvidenceHit(chunkId, version, sourceAnchor, text, productCode,
                    region, channel, validFrom, validUntil, TrustLevel.valueOf(trustValue));
            return new StoredEntry(version, new IndexedChunk(hit, space), seqNo, primaryTerm);
        } catch (RuntimeException failure) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch stored document is malformed", failure);
        }
    }

    private static String requiredText(JsonNode source, String field) {
        String value = textOrNull(source.get(field));
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value;
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Instant parseInstant(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return Instant.ofEpochMilli(node.asLong());
        }
        if (node.isTextual() && !node.asText().isBlank()) {
            return Instant.parse(node.asText());
        }
        throw new IllegalArgumentException("invalid validity bound");
    }

    private static boolean isSuccess(HttpResponse<String> response) {
        int status = response.statusCode();
        return status >= 200 && status < 300;
    }

    private static RetrievalUnavailableException conflictExhausted(String operation,
                                                                   String target) {
        return new RetrievalUnavailableException("Elasticsearch " + operation
                + " failed after " + MAX_WRITE_ATTEMPTS
                + " attempts due to version conflict for " + target, null);
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    // A null chunk is a tombstone: retain its version, not the withdrawn data.
    private record StoredEntry(long version, IndexedChunk chunk, Long seqNo, Long primaryTerm) {
    }

    private record PlannedWrite(IndexedChunk chunk, StoredEntry previous) {
    }
}
