package com.rerag.service.sync;

import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.PublishResult;
import com.rerag.service.retrieval.IndexedChunk;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads one configured business-table source and publishes its rows as a complete document version
 * through {@link IngestService#publishRows(DocumentMetadata, List)}. The whole batch is mapped and
 * validated before anything is published, so a failed row mapping or an over-limit query leaves
 * the previous version untouched. An empty source table publishes an empty snapshot that withdraws
 * every chunk from the previous version.
 *
 * <p>Limitations: the sync always performs a full snapshot read today. Incremental cursors are
 * supported by {@link BusinessDbSource#fetchRows(BusinessDbSourceConfig, java.time.Instant)} but
 * are not persisted, and a partial incremental result must never be published as a full snapshot
 * because it would withdraw unchanged rows. There is no document-catalog integration, scheduler,
 * HTTP endpoint, or content-fingerprint skip yet. The structured snapshot metadata uses the
 * {@link #DOCUMENT_SCOPE_WILDCARD} {@code "*"} sentinel for unused document-level scope; it does
 * not enter retrieval (applicability is per chunk), but future catalog integration must recognize
 * and handle that sentinel. Only single SELECT queries or a table/view are supported (no
 * {@code WITH}/CTE); configured SQL is administrator-trusted and should use a read-only database
 * account.
 */
public final class BusinessDbSyncService {

    /**
     * Document-level scope placeholder used for structured sources. Structured rows carry their
     * own applicability on every chunk, so the snapshot metadata's document-level scope is unused
     * and does not enter retrieval; a future document catalog must handle this sentinel explicitly.
     */
    static final String DOCUMENT_SCOPE_WILDCARD = "*";

    private final Map<String, BusinessDbSourceConfig> sources;
    private final BusinessDbSource source;
    private final IngestService ingestService;
    private final BusinessDbRowMapper rowMapper = new BusinessDbRowMapper();

    public BusinessDbSyncService(List<BusinessDbSourceConfig> sources, BusinessDbSource source,
                                 IngestService ingestService) {
        Objects.requireNonNull(sources, "sources");
        Map<String, BusinessDbSourceConfig> byId = new LinkedHashMap<>();
        java.util.Set<String> documentIds = new java.util.HashSet<>();
        for (BusinessDbSourceConfig config : sources) {
            Objects.requireNonNull(config, "source config");
            if (byId.putIfAbsent(config.id(), config) != null) {
                throw new IllegalArgumentException(
                        "Duplicate business DB source id: " + config.id());
            }
            if (!documentIds.add(config.documentId())) {
                throw new IllegalArgumentException(
                        "Duplicate business DB documentId: " + config.documentId());
            }
        }
        this.sources = Map.copyOf(byId);
        this.source = Objects.requireNonNull(source, "source");
        this.ingestService = Objects.requireNonNull(ingestService, "ingestService");
    }

    public BusinessDbSyncService(BusinessDbProperties properties, BusinessDbSource source,
                                 IngestService ingestService) {
        this(Objects.requireNonNull(properties, "properties").sources(), source, ingestService);
    }

    public SyncResult sync(String sourceId, long version) {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        BusinessDbSourceConfig config = sources.get(sourceId);
        if (config == null) {
            throw new IllegalArgumentException("Unknown business DB source: " + sourceId);
        }
        DocumentMetadata metadata = metadata(config, version);
        List<Map<String, Object>> rows = source.fetchRows(config, null);
        List<IndexedChunk> chunks = rowMapper.mapRows(config, metadata, rows);
        PublishResult result = ingestService.publishRows(metadata, chunks);
        return new SyncResult(metadata.documentId(), version, chunks.size(), result.changed());
    }

    private static DocumentMetadata metadata(BusinessDbSourceConfig config, long version) {
        return new DocumentMetadata(config.documentId(), version, config.knowledgeSpace(),
                config.trustLevelDefault(), null,
                DOCUMENT_SCOPE_WILDCARD, DOCUMENT_SCOPE_WILDCARD, null, null);
    }
}
