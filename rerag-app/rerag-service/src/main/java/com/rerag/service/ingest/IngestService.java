package com.rerag.service.ingest;

import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceSchema;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;

/**
 * Parses a document and publishes one version as a set of evidence chunks. The parser assigns
 * content-addressed chunk ids, so an unchanged row keeps its id across versions. The previous
 * version snapshot is used after a successful publish to withdraw rows that disappeared.
 *
 * <p>The index publishes the whole version atomically: any conflict leaves every previous chunk
 * untouched. After a successful publish, chunks that disappeared from the previous version are
 * withdrawn through the new version; if the version store rejects a changed same-version replay,
 * nothing is written. Document-version snapshots remain process-local until PostgreSQL persistence
 * is implemented.
 *
 * <p>The returned {@link PublishResult} carries the immutable chunk-id snapshot and whether this
 * call actually changed index state. An idempotent replay reports {@code changed=false} so a caller
 * does not roll back evidence that was already live before the request.
 *
 * <p>Input-policy failures throw {@link IngestValidationException} (an
 * {@code IllegalArgumentException} subtype) so the HTTP layer can map only those to 400. A
 * same-version conflict raised while publishing is translated to
 * {@link IngestException#ERROR_CODE_VERSION_CONFLICT}; a replay of an already withdrawn version is
 * rejected with {@link IngestException#ERROR_CODE_VERSION_WITHDRAWN}.
 *
 * <p>Every change that actually mutates the index bumps the shared {@link KnowledgeEpoch} so cached
 * answers produced from older evidence become misses. An idempotent replay reports
 * {@code changed=false} and deliberately leaves the epoch untouched: nothing in the knowledge base
 * changed, and bumping would needlessly discard warm cache entries.
 *
 * <p>The epoch is a required constructor argument on purpose. A convenience constructor that
 * created a private epoch would silently fail to invalidate an answer cache that uses a different
 * epoch instance, so callers must pass the same epoch used by the answer path.
 */
public final class IngestService {

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(".md", ".markdown", ".txt");
    private static final Set<String> BINARY_EXTENSIONS = Set.of(".pdf", ".jpg", ".jpeg", ".png");
    private static final int MAX_CONTENT_BYTES = 2 * 1024 * 1024;

    private final ParserClient parserClient;
    private final ChunkIndexWriter indexWriter;
    private final DocumentVersionStore versionStore;
    private final KnowledgeEpoch knowledgeEpoch;
    private final KnowledgeSpaceSchemaRegistry schemaRegistry;

    public IngestService(ParserClient parserClient, ChunkIndexWriter indexWriter,
                         DocumentVersionStore versionStore, KnowledgeEpoch knowledgeEpoch) {
        this(parserClient, indexWriter, versionStore, knowledgeEpoch,
                KnowledgeSpaceSchemaRegistry.openDefault());
    }

    public IngestService(ParserClient parserClient, ChunkIndexWriter indexWriter,
                         DocumentVersionStore versionStore, KnowledgeEpoch knowledgeEpoch,
                         KnowledgeSpaceSchemaRegistry schemaRegistry) {
        this.parserClient = Objects.requireNonNull(parserClient, "parserClient");
        this.indexWriter = Objects.requireNonNull(indexWriter, "indexWriter");
        this.versionStore = Objects.requireNonNull(versionStore, "versionStore");
        this.knowledgeEpoch = Objects.requireNonNull(knowledgeEpoch, "knowledgeEpoch");
        this.schemaRegistry = Objects.requireNonNull(schemaRegistry, "schemaRegistry");
    }

    public PublishResult ingest(DocumentMetadata metadata, String filename, String content) {
        return ingest(metadata, filename, content, ChunkStrategy.STRUCTURED, null);
    }

    public PublishResult ingest(DocumentMetadata metadata, String filename, String content,
                                ChunkStrategy strategy, com.rerag.service.retrieval.EmbeddingProvider provider) {
        Objects.requireNonNull(metadata, "metadata");
        requireValidDimensions(metadata);
        requireText(filename, "filename");
        requireText(content, "content");
        requireSupportedExtension(filename, SUPPORTED_EXTENSIONS,
                "Supported extensions: .md, .markdown, .txt");
        requireContentSize(content.getBytes(StandardCharsets.UTF_8).length,
                "Document exceeds the 2 MiB UTF-8 content limit");
        requirePublishableVersion(metadata);

        List<ParsedChunk> parsed = "course".equals(metadata.knowledgeSpace())
                ? parserClient.parseCourse(metadata.documentId(), filename, content)
                : parserClient.parse(metadata.documentId(), filename, content);
        return publish(metadata, strategy.split(content, parsed, provider));
    }

    public PublishResult ingestPdf(DocumentMetadata metadata, String filename, byte[] content) {
        Objects.requireNonNull(metadata, "metadata");
        requireValidDimensions(metadata);
        requireText(filename, "filename");
        Objects.requireNonNull(content, "content");
        if (content.length == 0) {
            throw new IngestValidationException("content must not be empty");
        }
        requireSupportedExtension(filename, BINARY_EXTENSIONS, "Supported extensions: .pdf, .png, .jpg, .jpeg");
        requireContentSize(content.length, "Document exceeds the 2 MiB content limit");
        requirePublishableVersion(metadata);

        List<ParsedChunk> parsed;
        try {
            parsed = parserClient.parsePdf(metadata.documentId(), filename, content);
        } catch (UnsupportedOperationException failure) {
            throw new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE,
                    "Parser service does not support PDF ingestion", failure);
        }
        return publish(metadata, parsed);
    }

    /**
     * Publishes a structured snapshot that was not produced by the parser service. Chunk ids and
     * per-row applicability are already resolved by the caller, so this path reuses the same
     * validation, version-store, index-publish, epoch, deletion and withdrawal rules as
     * {@link #ingest(DocumentMetadata, String, String)}.
     */
    public PublishResult publishRows(DocumentMetadata metadata, List<IndexedChunk> chunks) {
        Objects.requireNonNull(metadata, "metadata");
        requireNoNulMetadata(metadata);
        List<IndexedChunk> validatedChunks = validateIndexedChunks(metadata, chunks);
        requirePublishableVersion(metadata);
        return publishSnapshot(metadata, validatedChunks);
    }

    private PublishResult publish(DocumentMetadata metadata, List<ParsedChunk> parsed) {
        requireNoNulMetadata(metadata);
        List<ParsedChunk> validatedChunks = validateChunks(parsed);
        List<IndexedChunk> chunks = validatedChunks.stream()
                .map(chunk -> toIndexedChunk(metadata, chunk))
                .toList();
        return publishSnapshot(metadata, chunks);
    }

    private PublishResult publishSnapshot(DocumentMetadata metadata, List<IndexedChunk> chunks) {
        Set<String> currentChunkIds = chunks.stream()
                .map(chunk -> chunk.hit().chunkId())
                .collect(LinkedHashSet::new, Set::add, Set::addAll);

        Optional<Set<String>> recordedSnapshot = versionStore.chunkIds(
                metadata.documentId(), metadata.version());
        // 同版本已有记录：要么是完全相同的幂等重放（changed=false，不 bump epoch、不撤回任何 chunk），
        // 要么 chunk 集合不同（同版本冲突，直接拒绝，且不改动索引）。
        boolean changed = recordedSnapshot.isEmpty();
        if (recordedSnapshot.isPresent() && !recordedSnapshot.get().equals(currentChunkIds)) {
            throw new IngestException(IngestException.ERROR_CODE_VERSION_CONFLICT,
                    "Document " + metadata.documentId() + " version " + metadata.version()
                            + " was already published with a different chunk set");
        }
        // 只有真正的新版本才需要对比上一版本快照，计算“本版本消失的 chunk”并稍后撤回；
        // 同版本重放时 previousChunkIds 为空，不会误撤回当前版本仍存活的 chunk。
        Set<String> previousChunkIds = recordedSnapshot.isPresent() ? Set.of()
                : versionStore.chunkIdsBefore(metadata.documentId(), metadata.version())
                        .orElse(Set.of());
        Set<String> removedChunkIds = new LinkedHashSet<>(previousChunkIds);
        removedChunkIds.removeAll(currentChunkIds);

        try {
            indexWriter.publishVersion(chunks);
        } catch (IllegalArgumentException failure) {
            // The version store only knows chunk ids, so a metadata-only change at the same version
            // is detected by the index. Present it as the same version conflict callers already
            // handle instead of an unclassified programming error.
            throw new IngestException(IngestException.ERROR_CODE_VERSION_CONFLICT,
                    "Document " + metadata.documentId() + " version " + metadata.version()
                            + " conflicts with evidence already published for that version",
                    failure);
        }
        if (changed) {
            // The index now contains different evidence; invalidate before any later cleanup step
            // can fail, so a half-completed call cannot leave a stale answer cacheable.
            knowledgeEpoch.bump();
        }
        // 新版本已写入索引且 epoch 已提升后才清理旧版本残留 chunk；即使这里失败，缓存也已被失效，
        // 不会出现“旧价格还能命中缓存”的情况。最后才记录版本快照，保证快照只在索引实际发布后落库。
        for (String chunkId : removedChunkIds) {
            indexWriter.withdraw(chunkId, metadata.version());
        }
        // During an asynchronous refresh a concurrent request may have read the previous
        // snapshot under the bumped cache epoch. Invalidate that interval as well.
        if (changed && indexWriter.refreshSearch()) {
            knowledgeEpoch.bump();
        }
        versionStore.record(metadata.documentId(), metadata.version(), currentChunkIds);
        return new PublishResult(currentChunkIds, changed);
    }

    public void withdraw(String documentId, long version) {
        requireText(documentId, "documentId");
        if (version <= 0) {
            throw new IngestValidationException("version must be positive");
        }
        Set<String> chunkIds = versionStore.chunkIds(documentId, version)
                .orElseThrow(() -> new IngestException(
                        IngestException.ERROR_CODE_VERSION_NOT_FOUND,
                        "No recorded chunk snapshot for document " + documentId
                                + " version " + version));
        try {
            for (String chunkId : chunkIds) {
                indexWriter.withdraw(chunkId, version);
            }
            indexWriter.refreshSearch();
            versionStore.markWithdrawn(documentId, version);
        } finally {
            // Even a withdrawal that fails midway may have removed some evidence, and the caller
            // cannot rely on the version marker. Invalidate conservatively so no cached answer can
            // outlive a partially applied withdrawal.
            knowledgeEpoch.bump();
        }
    }

    private void requireValidDimensions(DocumentMetadata metadata) {
        KnowledgeSpaceSchema schema = schemaRegistry.schemaFor(metadata.knowledgeSpace());
        List<String> unknown = schema.unknownDimensions(metadata.dimensions());
        if (!unknown.isEmpty()) {
            throw new IngestValidationException(
                    "unknown dimension(s) for knowledge space: " + String.join(", ", unknown));
        }
        List<String> missing = schema.missingRequired(metadata.dimensions());
        if (!missing.isEmpty()) {
            throw new IngestValidationException(
                    missing.get(0) + " is required by the knowledge space schema");
        }
    }

    private void requirePublishableVersion(DocumentMetadata metadata) {
        // Withdrawal is checked before staleness so replaying an older version that was explicitly
        // withdrawn reports the more specific, actionable code instead of a generic stale error.
        if (versionStore.isWithdrawn(metadata.documentId(), metadata.version())) {
            throw new IngestException(IngestException.ERROR_CODE_VERSION_WITHDRAWN,
                    "Document " + metadata.documentId() + " version " + metadata.version()
                            + " was withdrawn; publish a higher version");
        }
        long latestVersion = versionStore.latestVersion(metadata.documentId()).orElse(0);
        if (metadata.version() < latestVersion) {
            throw new IngestException(IngestException.ERROR_CODE_VERSION_STALE,
                    "Document " + metadata.documentId() + " version " + metadata.version()
                            + " is older than the latest recorded version " + latestVersion);
        }
    }

    private static void requireSupportedExtension(String filename, Set<String> supported,
                                                  String message) {
        String name = filename.substring(Math.max(filename.lastIndexOf('/'),
                filename.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
        if (!supported.contains(extension)) {
            throw new IngestValidationException(message);
        }
    }

    private static void requireContentSize(int byteLength, String message) {
        if (byteLength > MAX_CONTENT_BYTES) {
            throw new IngestTooLargeException(message);
        }
    }

    private static List<ParsedChunk> validateChunks(List<ParsedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            throw new IngestValidationException("Parser returned no chunks");
        }
        Set<String> ids = new HashSet<>();
        for (ParsedChunk chunk : chunks) {
            if (chunk == null) {
                throw new IngestValidationException("Parser returned a null chunk");
            }
            requireText(chunk.chunkId(), "chunkId");
            requireNoNul(chunk.chunkId(), "chunkId");
            requireText(chunk.chunkType(), "chunkType");
            requireText(chunk.sourceAnchor(), "sourceAnchor");
            requireText(chunk.text(), "text");
            if (!ids.add(chunk.chunkId())) {
                throw new IngestValidationException("Duplicate chunk id: " + chunk.chunkId());
            }
        }
        return chunks;
    }

    /**
     * Structured snapshots may leave document-level dimensions empty as a sentinel because every
     * chunk carries its own applicability. Any non-empty metadata dimensions map must still obey
     * the target space schema, and this check runs even for an empty snapshot.
     */
    private void requireValidSnapshotMetadata(DocumentMetadata metadata) {
        KnowledgeSpaceSchema schema = schemaRegistry.schemaFor(metadata.knowledgeSpace());
        if (metadata.dimensions().isEmpty()) {
            return;
        }
        List<String> unknown = schema.unknownDimensions(metadata.dimensions());
        if (!unknown.isEmpty()) {
            throw new IngestValidationException(
                    "unknown dimension(s) for knowledge space: " + String.join(", ", unknown));
        }
        List<String> missing = schema.missingRequired(metadata.dimensions());
        if (!missing.isEmpty()) {
            throw new IngestValidationException(
                    missing.get(0) + " is required by the knowledge space schema");
        }
    }

    private List<IndexedChunk> validateIndexedChunks(DocumentMetadata metadata,
                                                     List<IndexedChunk> chunks) {
        if (chunks == null) {
            throw new IngestValidationException("Chunks must not be null");
        }
        requireValidSnapshotMetadata(metadata);
        if (chunks.isEmpty()) {
            // A structured source can become empty; an empty snapshot is valid and withdraws all
            // chunks from the previous version. Parser-backed ingestion still requires chunks.
            return chunks;
        }
        KnowledgeSpaceSchema schema = schemaRegistry.schemaFor(metadata.knowledgeSpace());
        Set<String> ids = new HashSet<>();
        for (IndexedChunk chunk : chunks) {
            if (chunk == null) {
                throw new IngestValidationException("Chunks must not contain null");
            }
            EvidenceHit hit = chunk.hit();
            requireNoNul(hit.chunkId(), "chunkId");
            requireNoNul(hit.sourceAnchor(), "sourceAnchor");
            requireNoNul(hit.text(), "text");
            for (Map.Entry<String, String> dimension : hit.dimensions().entrySet()) {
                requireNoNul(dimension.getKey(), "dimension key");
                requireNoNul(dimension.getValue(), "dimension " + dimension.getKey());
            }
            requireNoNul(chunk.space(), "space");
            if (hit.documentVersion() != metadata.version()) {
                throw new IngestValidationException("Chunk " + hit.chunkId()
                        + " version " + hit.documentVersion()
                        + " does not match document version " + metadata.version());
            }
            if (!chunk.space().equals(metadata.knowledgeSpace())) {
                throw new IngestValidationException("Chunk " + hit.chunkId()
                        + " space does not match document knowledge space");
            }
            List<String> unknown = schema.unknownDimensions(hit.dimensions());
            if (!unknown.isEmpty()) {
                throw new IngestValidationException("Chunk " + hit.chunkId()
                        + " has unknown dimension(s): " + String.join(", ", unknown));
            }
            List<String> missing = schema.missingRequired(hit.dimensions());
            if (!missing.isEmpty()) {
                throw new IngestValidationException("Chunk " + hit.chunkId()
                        + " is missing required dimension " + missing.get(0));
            }
            if (!ids.add(hit.chunkId())) {
                throw new IngestValidationException("Duplicate chunk id: " + hit.chunkId());
            }
        }
        return chunks;
    }

    private static IndexedChunk toIndexedChunk(DocumentMetadata metadata, ParsedChunk chunk) {
        String chunkId = metadata.documentId() + ":" + chunk.chunkId();
        String anchor = sourceAnchor(chunk);
        EvidenceHit hit = new EvidenceHit(chunkId, metadata.version(), anchor, chunk.text(),
                metadata.dimensions(), metadata.validFrom(), metadata.validUntil(),
                metadata.trustLevel());
        return new IndexedChunk(hit, metadata.knowledgeSpace());
    }

    private static String sourceAnchor(ParsedChunk chunk) {
        String headingPath = String.join("/", chunk.headingPath());
        return headingPath.isBlank() ? chunk.sourceAnchor()
                : headingPath + "#" + chunk.sourceAnchor();
    }

    private static void requireNoNulMetadata(DocumentMetadata metadata) {
        requireNoNul(metadata.documentId(), "documentId");
        requireNoNul(metadata.knowledgeSpace(), "knowledgeSpace");
        for (Map.Entry<String, String> dimension : metadata.dimensions().entrySet()) {
            requireNoNul(dimension.getKey(), "dimension key");
            requireNoNul(dimension.getValue(), "dimension " + dimension.getKey());
        }
    }

    private static void requireNoNul(String value, String name) {
        if (Objects.requireNonNull(value, name).indexOf('\0') >= 0) {
            throw new IngestValidationException(name + " must not contain NUL");
        }
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IngestValidationException(name + " must not be blank");
        }
        requireNoNul(value, name);
    }
}
