package com.rerag.service.retrieval.es;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.EmbeddingDimensionMismatchException;
import com.rerag.service.retrieval.EmbeddingException;
import com.rerag.service.retrieval.EmbeddingProvider;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.Reranker;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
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
 * fail-closed and returns an empty list without issuing a search request. Dimensions are stored in
 * a {@code flattened} object field and filtered dynamically as {@code dimensions.<key>} terms.
 *
 * <p>Writes use Elasticsearch optimistic concurrency: mget supplies {@code _seq_no} and
 * {@code _primary_term}, existing document PUT/bulk writes carry {@code if_seq_no} and
 * {@code if_primary_term} (new documents omit them). A 409 or
 * {@code version_conflict_engine_exception} triggers a fresh mget and re-evaluation, with at most
 * {@value #MAX_WRITE_ATTEMPTS} attempts before failing as
 * {@link RetrievalUnavailableException}. The default mode performs exact applicability matching
 * ordered by {@code chunkId}. When {@code rerag.elasticsearch.hybrid-enabled=true} and the
 * question is non-blank, search runs a BM25 leg (shared filters plus a multi-match on {@code text})
 * and, when an embedding provider is available, a kNN leg over the {@code vector} field; the
 * ranked lists are fused in Java with reciprocal rank fusion and optionally reranked. An embedding
 * failure during search degrades log-free to BM25-only, and a reranker failure or invalid reranker
 * output (empty, incomplete, duplicate, unknown or altered hits) degrades log-free to the fused
 * order; eligibility filters and the empty-grant fail-closed rule are identical in every mode. Enabling hybrid retrieval on an existing index, or changing
 * {@code rerag.elasticsearch.embedding-dimensions}, requires recreating the index; existing
 * mappings are validated and rejected with a typed error when the vector field is missing or
 * incompatible. Writes compute and validate embeddings before creating the index or issuing any
 * index/document request, only when hybrid mode is enabled and a provider is present; tombstones
 * are never embedded. The ingest service refreshes once per document, after any tombstones.
 * {@link #publishVersion(List)} uses the bulk API: validation happens before
 * any write, but a bulk request is not transactional, so a transport or partial bulk failure is
 * reported as a typed failure after some writes may already have been applied.
 */
public final class ElasticsearchEvidenceIndex
        implements EvidenceRetriever, ChunkIndexWriter, RetrievalSourceAware {

    private static final String JSON = "application/json";
    private static final String NDJSON = "application/x-ndjson";
    private static final int MAX_WRITE_ATTEMPTS = 3;

    private final ElasticsearchClient client;
    private final ElasticsearchProperties properties;
    private final EmbeddingProvider embeddingProvider;
    private final Reranker reranker;
    private ParallelRecall parallel = new ParallelRecall(0,1800);
    private boolean adaptiveRerank;

    /** Configure once during pipeline construction, before exposing this index. */
    public void configureRecall(int max, long timeout, boolean adaptive) {
        parallel = new ParallelRecall(max,timeout);
        adaptiveRerank = adaptive;
    }

    public ElasticsearchEvidenceIndex(ElasticsearchProperties properties) {
        this(properties, null, null);
    }

    public ElasticsearchEvidenceIndex(ElasticsearchProperties properties,
                                      EmbeddingProvider embeddingProvider, Reranker reranker) {
        this(new ElasticsearchClient(properties), embeddingProvider, reranker);
    }

    ElasticsearchEvidenceIndex(ElasticsearchClient client) {
        this(client, null, null);
    }

    ElasticsearchEvidenceIndex(ElasticsearchClient client, EmbeddingProvider embeddingProvider,
                               Reranker reranker) {
        this.client = Objects.requireNonNull(client, "client");
        this.properties = client.properties();
        this.embeddingProvider = embeddingProvider;
        this.reranker = reranker;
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
        ElasticsearchQueryBuilder.validateSearchable(query);
        if (query.grantedSpaces().isEmpty()) {
            return List.of();
        }
        if (!hybridSearchEnabled(query.request())) {
            Optional<ObjectNode> request = ElasticsearchQueryBuilder.searchRequest(query);
            if (request.isEmpty()) {
                return List.of();
            }
            return parseSearchHits(query,executeSearch(request.get()));
        }
        return searchHybrid(query);
    }

    /** Independent rankings from exactly the same authorization and applicability filters. */
    public record Rankings(List<EvidenceHit> lexical, List<EvidenceHit> dense,
                           List<EvidenceHit> fused, List<EvidenceHit> ranked,
                           boolean vectorAvailable, String rerankStatus) {}

    /** Candidate discovery and bounded, exact-subject supplementation use exactly the same ACLs as BM25. */
    public List<EvidenceHit> articles(EvidenceQuery query, String subject) {
        if (query.grantedSpaces().isEmpty()) return List.of();
        if (subject == null) return parseSearchHits(query,
                executeSearch(ElasticsearchQueryBuilder.bm25SearchRequest(query,32)),null);
        ObjectNode body = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();
        body.put("size",33);
        var bool = (ObjectNode) body.at("/query/bool");
        bool.putArray("must").addObject().putObject("match_phrase").put("text",subject);
        return parseChunks(executeSearch(body)).stream().map(IndexedChunk::hit).toList();
    }

    public Rankings compare(EvidenceQuery query) {
        return compare(query, false);
    }

    /** Apply the chosen fusion BEFORE invoking the production reranker. */
    public Rankings compare(EvidenceQuery query, boolean dynamic) {
        return compare(query, dynamic, true, true, properties.rrfK(), null);
    }

    /** One request-local sheet, never reused by the shared index. Scores stay in their own scale. */
    public static final class ScoreSheet {
        private final Map<String, Double> lexical = new HashMap<>();
        private final Map<String, Double> dense = new HashMap<>();

        public Double score(EvidenceHit hit, boolean vector) {
            return (vector ? dense : lexical).get(hit.chunkId() + "@" + hit.documentVersion());
        }
    }

    public Rankings study(EvidenceQuery query, boolean vectors, boolean rerank, int k, ScoreSheet sheet) {
        if (k < 1 || k > 200) throw new IllegalArgumentException("RRF constant");
        return compare(query, false, vectors, rerank, k, Objects.requireNonNull(sheet));
    }

    private Rankings compare(EvidenceQuery query, boolean dynamic, boolean vectors, boolean rerank,
                             int constant, ScoreSheet sheet) {
        ElasticsearchQueryBuilder.validateSearchable(query);
        if (query.grantedSpaces().isEmpty()) {
            return new Rankings(List.of(), List.of(), List.of(), List.of(), false, "EMPTY");
        }
        int k = query.request().limit();
        var runner = sheet == null ? parallel : new ParallelRecall(0,1800);
        var legs = runner.run(() -> parseSearchHits(query,executeSearch(
                ElasticsearchQueryBuilder.bm25SearchRequest(query, properties.candidateLimit())),
                sheet == null ? null : sheet.lexical), vectors && properties.hybridEnabled() && embeddingProvider != null
                ? () -> vectorHits(query, sheet == null ? null : sheet.dense) : null);
        List<EvidenceHit> lexical = legs.lexical();
        List<EvidenceHit> dense = legs.dense();
        List<EvidenceHit> fused = dense == null ? lexical
                : RrfFusion.fuse(List.of(lexical, dense), constant);
        if (dynamic && dense != null) {
            fused = com.rerag.service.reasoning.ExperimentPolicy.weighted(
                    new Rankings(lexical, dense, fused, List.of(), true, "PENDING"), query.request().question());
        }
        List<EvidenceHit> ranked = rerank ? applyReranker(query, fused) : fused;
        String status = !rerank ? "SKIPPED" : reranker == null ? "DISABLED" : fused.isEmpty() ? "EMPTY"
                : ranked == fused ? "FALLBACK" : "OK";
        // Preserve pre-cutoff positions for explaining a top-k result in the classroom.
        if (sheet != null) return new Rankings(lexical, dense == null ? List.of() : dense,
                fused, limit(ranked, k), dense != null, status);
        return new Rankings(limit(lexical, k), dense == null ? List.of() : limit(dense, k),
                limit(fused, k), limit(ranked, k), dense != null, status);
    }

    /** Private administrative export, without text. Each page has a stable, unique cursor. */
    public List<Map<String,Object>> vectorPage(String after, int size) {
        if (size < 1 || size > 100) throw new IllegalArgumentException("Page size");
        var body = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        body.put("size", size);
        body.putArray("_source").add("chunkId").add("documentVersion").add("knowledgeSpace").add("vector");
        var filters = body.putObject("query").putObject("bool").putArray("filter");
        filters.addObject().putObject("term").put("withdrawn",false);
        filters.addObject().putObject("exists").put("field","vector");
        body.putArray("sort").addObject().put("chunkId","asc");
        if (!after.isEmpty()) body.putArray("search_after").add(after);
        List<Map<String,Object>> rows = new ArrayList<>();
        for (var hit : executeSearch(body).path("hits").path("hits")) {
            var doc = hit.path("_source");
            String id = doc.path("chunkId").asText();
            List<Float> vector = new ArrayList<>();
            doc.path("vector").forEach(v -> vector.add(v.floatValue()));
            if (vector.size() != properties.embeddingDimensions() || id.isEmpty()) {
                throw new IllegalStateException("Vector export mismatch");
            }
            rows.add(Map.of("chunk",id,"doc",id.split(":",2)[0],"rev",doc.path("documentVersion").asLong(),
                    "space",doc.path("knowledgeSpace").asText(),"vector",vector));
        }
        return rows;
    }

    /** Publication-only lookup. Caller has write and read grants on this exact knowledge space. */
    public List<EvidenceHit> graphDocument(String space, String document, int max) {
        if (space.isBlank() || document.isBlank() || max < 1 || max > 256) throw new IllegalArgumentException();
        var request = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        request.put("size", max + 1);
        request.putObject("_source").putArray("excludes").add("vector");
        var filter = request.putObject("query").putObject("bool").putArray("filter");
        filter.addObject().putObject("term").put("knowledgeSpace", space);
        filter.addObject().putObject("prefix").put("chunkId", document + ":");
        filter.addObject().putObject("term").put("withdrawn", false);
        request.putArray("sort").addObject().put("chunkId", "asc");
        return parseChunks(executeSearch(request)).stream().map(IndexedChunk::hit).toList();
    }

    /**
     * A small, complete scope for exact relation lookup. Never infer uniqueness from a top-k
     * sample. Incomplete shards and oversized scopes must use the normal retrieval path.
     */
    public List<EvidenceHit> smallScope(EvidenceQuery query) {
        if (query.grantedSpaces().size() != 1 || query.request().dimensions().isEmpty()) return List.of();
        int maximum = 64;
        ObjectNode request = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();
        request.put("size", maximum + 1);
        request.put("track_total_hits", maximum + 1);
        request.putObject("_source").putArray("excludes").add("vector");
        // This optional fast path deliberately returns empty on an incomplete response
        // so the caller can still perform a fresh, fully checked search.
        var response = rawSearch(request);
        var total = response.at("/hits/total");
        if (response.path("timed_out").asBoolean(true) || response.at("/_shards/failed").asInt(-1) != 0
                || !"eq".equals(total.path("relation").asText()) || total.path("value").asInt(-1) > maximum) {
            return List.of();
        }
        var chunks = parseChunks(response);
        if (chunks.size() != total.path("value").asInt(-1)) return List.of();
        return chunks.stream().map(IndexedChunk::hit).toList();
    }

    /** No graph labels may participate in ranking before the original evidence passes these filters. */
    public List<EvidenceHit> graphSources(EvidenceQuery query, Collection<String> ids) {
        if (ids.isEmpty() || query.grantedSpaces().isEmpty()) return List.of();
        if (ids.size() > 200) throw new IllegalArgumentException("Too many graph source IDs");
        ObjectNode request = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();
        request.put("size", ids.size());
        request.putObject("_source").putArray("excludes").add("vector");
        var filter = (ArrayNode) request.at("/query/bool/filter");
        var terms = filter.addObject().putObject("terms").putArray("chunkId");
        ids.forEach(terms::add);
        return parseChunks(executeSearch(request)).stream().map(IndexedChunk::hit).toList();
    }

    /** A vector backend may propose IDs only. Enforce the original ES filters again before returning any text. */
    public List<EvidenceHit> hydrate(EvidenceQuery query, Map<String,Long> versions) {
        if (versions.isEmpty() || query.grantedSpaces().isEmpty()) return List.of();
        if (versions.size() > 200) throw new IllegalArgumentException("Too many candidate ids");
        ObjectNode request = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();
        request.put("size",versions.size());
        var filter = (com.fasterxml.jackson.databind.node.ArrayNode) request.at("/query/bool/filter");
        var ids = filter.addObject().putObject("terms").putArray("chunkId");
        versions.keySet().forEach(ids::add);
        Map<String,EvidenceHit> accepted = new HashMap<>();
        for (var hit : parseSearchHits(query,executeSearch(request))) {
            if (Objects.equals(versions.get(hit.chunkId()), hit.documentVersion())) accepted.put(hit.chunkId(),hit);
        }
        var hits = versions.keySet().stream().map(accepted::get).filter(Objects::nonNull).toList();
        return limit(applyReranker(query, hits), query.request().limit());
    }

    /** No lexical search, fusion or rerank calls in the pure-vector control group. */
    public Rankings denseOnly(EvidenceQuery query) {
        ElasticsearchQueryBuilder.validateSearchable(query);
        if (query.grantedSpaces().isEmpty()) {
            return new Rankings(List.of(), List.of(), List.of(), List.of(), false, "EMPTY");
        }
        var hits = properties.hybridEnabled() ? vectorHits(query) : null;
        return new Rankings(List.of(), hits == null ? List.of() : limit(hits, query.request().limit()),
                List.of(), List.of(), hits != null, "DISABLED");
    }

    private boolean hybridSearchEnabled(EvidenceQuery.Request request) {
        // EvidenceQuery.Request rejects blank questions at construction; this check is defensive
        // only so the exact-lookup path remains reachable if that contract ever changes.
        return properties.hybridEnabled() && !request.question().isBlank();
    }

    private List<EvidenceHit> searchHybrid(EvidenceQuery query) {
        EvidenceQuery.Request request = query.request();
        int candidates = properties.candidateLimit();
        ObjectNode bm25Request = ElasticsearchQueryBuilder.bm25SearchRequest(query, candidates);
        var pair = parallel.run(() -> parseSearchHits(query,executeSearch(bm25Request)),
                embeddingProvider == null ? null : () -> vectorHits(query));
        List<EvidenceHit> bm25Hits = pair.lexical();
        List<List<EvidenceHit>> legs = new ArrayList<>();
        legs.add(bm25Hits);
        List<EvidenceHit> vectorHits = pair.dense();
        if (vectorHits != null) {
            legs.add(vectorHits);
        }
        List<EvidenceHit> fused = RrfFusion.fuse(legs, properties.rrfK());
        List<EvidenceHit> ranked = applyReranker(query, fused);
        return limit(ranked, request.limit());
    }

    /**
     * Runs the kNN leg when an embedding provider is available. Embedding failures and query
     * vector dimension mismatches degrade log-free to BM25-only by returning {@code null}.
     */
    private List<EvidenceHit> vectorHits(EvidenceQuery query) {
        return vectorHits(query, null);
    }

    private List<EvidenceHit> vectorHits(EvidenceQuery query, Map<String, Double> scores) {
        EmbeddingProvider provider = embeddingProvider;
        if (provider == null) {
            return null;
        }
        float[] vector;
        try {
            vector = provider.embed(query.request().question());
        } catch (RuntimeException failure) {
            return null;
        }
        if (!isUsableQueryVector(vector)) {
            return null;
        }
        ObjectNode knnRequest = ElasticsearchQueryBuilder.knnSearchRequest(query, vector,
                properties.candidateLimit(), properties.numCandidates());
        return parseSearchHits(query,executeSearch(knnRequest), scores);
    }

    private boolean isUsableQueryVector(float[] vector) {
        if (vector == null || vector.length == 0
                || vector.length != properties.embeddingDimensions()) {
            return false;
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private JsonNode rawSearch(ObjectNode body) {
        client.ensureIndex();
        return client.sendForJson("POST", "/" + client.indexPath() + "/_search",
                client.writeJson(body), JSON, "search");
    }

    private JsonNode executeSearch(ObjectNode body) {
        var result = rawSearch(body);
        // HTTP 200 can still be a partial search. Missing a shard can silently hide
        // a withdrawal or conflicting policy. Never publish or cache that evidence.
        if (result == null || result.path("timed_out").asBoolean()
                || result.path("_shards").path("failed").asInt() > 0) {
            throw new RetrievalUnavailableException("Incomplete Elasticsearch search", null);
        }
        return result;
    }

    private List<EvidenceHit> applyReranker(EvidenceQuery query,
                                            List<EvidenceHit> fused) {
        var request = query.request();
        Reranker current = reranker;
        if (current == null || fused.isEmpty()) {
            return fused;
        }
        int rerankLimit = properties.rerankLimit() == null
                ? fused.size() : Math.min(properties.rerankLimit(), fused.size());
        if (adaptiveRerank) rerankLimit = (int)Math.min(rerankLimit, 2L * request.limit());
        List<EvidenceHit> candidates = List.copyOf(fused.subList(0, rerankLimit));
        try {
            List<EvidenceHit> reranked = current.rerank(query, candidates);
            return validateReranked(reranked, candidates, request.limit());
        } catch (RuntimeException failure) {
            return fused;
        }
    }

    private static List<EvidenceHit> validateReranked(List<EvidenceHit> reranked,
                                                      List<EvidenceHit> candidates, int limit) {
        int expected = Math.min(limit, candidates.size());
        if (reranked == null || reranked.size() != expected) {
            throw new IllegalArgumentException("Reranker returned an incomplete result");
        }
        Map<String, EvidenceHit> byId = new HashMap<>();
        for (EvidenceHit candidate : candidates) {
            byId.put(candidate.chunkId(), candidate);
        }
        Set<String> seen = new HashSet<>();
        List<EvidenceHit> validated = new ArrayList<>();
        for (EvidenceHit hit : reranked) {
            if (hit == null) {
                throw new IllegalArgumentException("Reranker returned a null hit");
            }
            EvidenceHit canonical = byId.get(hit.chunkId());
            if (canonical == null || !canonical.equals(hit)) {
                throw new IllegalArgumentException(
                        "Reranker returned an unknown or altered hit");
            }
            if (!seen.add(hit.chunkId())) {
                throw new IllegalArgumentException("Reranker returned duplicate hits");
            }
            validated.add(canonical);
        }
        return List.copyOf(validated);
    }

    private static List<EvidenceHit> limit(List<EvidenceHit> hits, int limit) {
        if (hits.size() <= limit) {
            return hits;
        }
        return List.copyOf(hits.subList(0, limit));
    }

    @Override
    public UpsertOutcome upsert(IndexedChunk chunk) {
        Objects.requireNonNull(chunk, "chunk");
        EvidenceHit hit = chunk.hit();
        String chunkId = hit.chunkId();
        long version = hit.documentVersion();
        // Compute and validate embeddings before any index or document request.
        float[] vector = embedForWrite(chunk);
        client.ensureIndex();
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            StoredEntry previous = fetchCurrent(List.of(chunkId)).get(chunkId);
            if (previous == null) {
                HttpResponse<String> response = putLive(chunk, null, vector);
                if (isSuccess(response)) {
                    return UpsertOutcome.CREATED;
                }
                if (client.isVersionConflict(response)) {
                    continue;
                }
                throw client.failure(response, "index document");
            }
            if (version > previous.version()) {
                HttpResponse<String> response = putLive(chunk, previous, vector);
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
        // Compute and validate embeddings before any index or document request.
        Map<String, float[]> vectors = vectorWritesEnabled()
                ? embedAllForWrite(chunks) : Map.of();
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
            if (writeBulk(planned, vectors)) {
                return;
            }
        }
        throw conflictExhausted("publish version", "batch");
    }

    private boolean vectorWritesEnabled() {
        return properties.hybridEnabled() && embeddingProvider != null;
    }

    /** Embeds one live chunk when vector writes are enabled; tombstones never reach this path. */
    private float[] embedForWrite(IndexedChunk chunk) {
        if (!vectorWritesEnabled()) {
            return null;
        }
        String text = com.rerag.service.ingest.ChunkStrategy.embeddingInput(chunk.hit().chunkId(), chunk.hit().text());
        if (text == null || text.isBlank()) {
            return null;
        }
        return embedAllForWrite(List.of(chunk)).get(chunk.hit().chunkId());
    }

    private Map<String, float[]> embedAllForWrite(List<IndexedChunk> chunks) {
        List<String> texts = new ArrayList<>();
        List<String> chunkIds = new ArrayList<>();
        for (IndexedChunk chunk : chunks) {
            String text = com.rerag.service.ingest.ChunkStrategy.embeddingInput(chunk.hit().chunkId(), chunk.hit().text());
            if (text != null && !text.isBlank()) {
                chunkIds.add(chunk.hit().chunkId());
                texts.add(text);
            }
        }
        if (texts.isEmpty()) {
            return Map.of();
        }
        List<float[]> embeddings;
        try {
            embeddings = embeddingProvider.embedAll(texts);
        } catch (EmbeddingException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new EmbeddingException(
                    "Embedding provider failed while indexing evidence", failure);
        }
        if (embeddings == null) {
            throw new EmbeddingException("Embedding provider returned no vectors", null);
        }
        if (embeddings.size() != texts.size()) {
            throw new EmbeddingException("Embedding provider returned " + embeddings.size()
                    + " vectors for " + texts.size() + " chunks", null);
        }
        Map<String, float[]> result = new HashMap<>();
        for (int index = 0; index < texts.size(); index++) {
            result.put(chunkIds.get(index), validateVector(embeddings.get(index)));
        }
        return result;
    }

    private float[] validateVector(float[] vector) {
        if (vector == null) {
            throw new EmbeddingException("Embedding provider returned a null vector", null);
        }
        int expected = properties.embeddingDimensions();
        if (vector.length != expected) {
            throw new EmbeddingDimensionMismatchException(expected, vector.length);
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new EmbeddingException(
                        "Embedding vector contains a non-finite value", null);
            }
        }
        return vector;
    }

    @Override
    public boolean refreshSearch() {
        JsonNode result = client.sendForJson("POST", "/" + client.indexPath() + "/_refresh",
                null, null, "refresh published evidence");
        if (result.path("_shards").path("failed").asInt(-1) != 0) {
            throw new IllegalStateException("Evidence refresh failed");
        }
        return true;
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

    private HttpResponse<String> putLive(IndexedChunk chunk, StoredEntry previous,
                                         float[] vector) {
        String chunkId = chunk.hit().chunkId();
        String body = client.writeJson(ElasticsearchQueryBuilder.liveDocument(chunk, vector));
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

    private boolean writeBulk(List<PlannedWrite> planned, Map<String, float[]> vectors) {
        StringBuilder body = new StringBuilder();
        for (PlannedWrite write : planned) {
            String chunkId = write.chunk().hit().chunkId();
            StoredEntry previous = write.previous();
            Long seqNo = previous == null ? null : previous.seqNo();
            Long primaryTerm = previous == null ? null : previous.primaryTerm();
            body.append(client.writeJson(ElasticsearchQueryBuilder.bulkAction(
                    client.index(), chunkId, seqNo, primaryTerm))).append('\n');
            body.append(client.writeJson(ElasticsearchQueryBuilder.liveDocument(write.chunk(),
                    vectors.get(chunkId)))).append('\n');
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

    /**
     * 解析 {@code /_bulk} 的逐项结果，区分两类失败：
     * <ul>
     *   <li>非版本冲突的失败（如 4xx/5xx）：bulk 不是事务性的，部分项可能已经写入，因此立即抛出
     *       {@link RetrievalUnavailableException}，由调用方感知“可能部分生效”；</li>
     *   <li>纯版本冲突（409 / version_conflict_engine_exception）：返回 false，让上层重新 mget、
     *       重新规划并重试，直到 {@code MAX_WRITE_ATTEMPTS} 耗尽。</li>
     * </ul>
     * 若 {@code errors=true} 但 items 中找不到任何具体失败项，则作为未知部分失败处理（保守失败）。
     */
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

    private List<EvidenceHit> parseSearchHits(EvidenceQuery query, JsonNode response) {
        return parseSearchHits(query, response, null);
    }

    private List<EvidenceHit> parseSearchHits(EvidenceQuery query, JsonNode response, Map<String, Double> scores) {
        if (scores != null) {
            for (var row : response.path("hits").path("hits")) {
                var source = row.path("_source");
                if (row.path("_score").isNumber()) {
                    scores.put(source.path("chunkId").asText(row.path("_id").asText()) + "@"
                            + source.path("documentVersion").asLong(), row.path("_score").asDouble());
                }
            }
        }
        var chunks = parseChunks(response);
        var anchors = TableContext.anchors(chunks);
        if (anchors.isEmpty()) return chunks.stream().map(IndexedChunk::hit).toList();
        // One bounded lookup per ranking leg. Repeat the complete visibility filter.
        ObjectNode request = ElasticsearchQueryBuilder.searchRequest(query).orElseThrow();
        var filters = (ArrayNode) request.at("/query/bool/filter");
        var terms = filters.addObject().putObject("terms").putArray("sourceAnchor");
        anchors.forEach(terms::add);
        request.putObject("_source").putArray("excludes").add("vector");
        request.put("size", TableContext.MAX_ANCHORS + 1);
        var related = parseChunks(executeSearch(request));
        if (related.size() > TableContext.MAX_ANCHORS) return chunks.stream().map(IndexedChunk::hit).toList();
        var context = new TableContext(related);
        return chunks.stream().map(context::enrich).toList();
    }

    private List<IndexedChunk> parseChunks(JsonNode response) {
        JsonNode hitsNode = response.path("hits").path("hits");
        if (!hitsNode.isArray()) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch search response is missing hits", null);
        }
        List<IndexedChunk> hits = new ArrayList<>();
        for (JsonNode hitNode : hitsNode) {
            JsonNode source = hitNode.get("_source");
            if (source == null || !source.isObject()) {
                throw new RetrievalUnavailableException(
                        "Elasticsearch search response hit is missing _source", null);
            }
            StoredEntry entry = parseStored(source, hitNode.path("_id").asText(null), null, null);
            if (entry.chunk() != null) {
                hits.add(entry.chunk());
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
            String trustValue = requiredText(source, "trust");
            String space = requiredText(source, "knowledgeSpace");
            Map<String, String> dimensions = parseDimensions(source.get("dimensions"));
            Instant validFrom = parseInstant(source.get("validFrom"));
            Instant validUntil = parseInstant(source.get("validUntil"));
            EvidenceHit hit = new EvidenceHit(chunkId, version, sourceAnchor, text, dimensions,
                    validFrom, validUntil, TrustLevel.valueOf(trustValue));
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

    private static Map<String, String> parseDimensions(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("missing dimensions");
        }
        Map<String, String> dimensions = new HashMap<>();
        node.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            if (value == null || value.isNull() || !value.isTextual()) {
                throw new IllegalArgumentException(
                        "dimension " + entry.getKey() + " must be a string");
            }
            dimensions.put(entry.getKey(), value.asText());
        });
        return Dimensions.of(dimensions);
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
