package com.rerag.service.ingest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Process-local reference implementation for development and tests, registered only by
 * {@code LocalReasoningConfig} in memory retrieval mode. It is not durable and is not suitable for
 * a production deployment; a production adapter persists the same port in PostgreSQL.
 *
 * <p>The entry keeps only the chunk count. The full chunk-id snapshot continues to live in
 * {@link DocumentVersionStore}, so this class never becomes a second, divergent copy of it.
 */
public final class InMemoryDocumentCatalog implements DocumentCatalog {

    private final Map<String, NavigableMap<Long, DocumentCatalogEntry>> byDocument = new HashMap<>();

    @Override
    public synchronized void save(DocumentMetadata metadata, Set<String> chunkIds,
                                  Instant updatedAt) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(chunkIds, "chunkIds");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (chunkIds.isEmpty()) {
            throw new IllegalArgumentException("chunkIds must not be empty");
        }
        chunkIds.forEach(chunkId -> requireText(chunkId, "chunkId"));
        byDocument.computeIfAbsent(metadata.documentId(), key -> new TreeMap<>())
                .put(metadata.version(),
                        new DocumentCatalogEntry(metadata, chunkIds.size(), updatedAt));
    }

    @Override
    public synchronized Optional<DocumentCatalogEntry> find(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        NavigableMap<Long, DocumentCatalogEntry> versions = byDocument.get(documentId);
        return versions == null
                ? Optional.empty()
                : Optional.ofNullable(versions.get(version));
    }

    @Override
    public synchronized Optional<DocumentCatalogEntry> latest(String documentId) {
        requireDocumentId(documentId);
        NavigableMap<Long, DocumentCatalogEntry> versions = byDocument.get(documentId);
        return versions == null || versions.isEmpty()
                ? Optional.empty()
                : Optional.of(versions.lastEntry().getValue());
    }

    @Override
    public synchronized List<DocumentCatalogEntry> listByKnowledgeSpace(String knowledgeSpace) {
        requireText(knowledgeSpace, "knowledgeSpace");
        List<DocumentCatalogEntry> entries = new ArrayList<>();
        byDocument.values().forEach(versions -> versions.values().stream()
                .filter(entry -> entry.metadata().knowledgeSpace().equals(knowledgeSpace))
                .forEach(entries::add));
        entries.sort(Comparator
                .comparing((DocumentCatalogEntry entry) -> entry.metadata().documentId())
                .thenComparingLong(entry -> entry.metadata().version()));
        return List.copyOf(entries);
    }

    @Override
    public synchronized List<DocumentCatalogEntry> listByDocument(String documentId) {
        requireDocumentId(documentId);
        NavigableMap<Long, DocumentCatalogEntry> versions = byDocument.get(documentId);
        return versions == null ? List.of() : List.copyOf(versions.values());
    }

    @Override
    public synchronized void remove(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        NavigableMap<Long, DocumentCatalogEntry> versions = byDocument.get(documentId);
        if (versions == null) {
            return;
        }
        versions.remove(version);
        if (versions.isEmpty()) {
            byDocument.remove(documentId);
        }
    }

    private static void requireDocumentId(String documentId) {
        requireText(documentId, "documentId");
    }

    private static void requireVersion(long version) {
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
