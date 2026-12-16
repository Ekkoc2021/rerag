package com.rerag.service.ingest;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;

/** Process-local reference implementation; snapshots are immutable and insertion-order free. */
public final class InMemoryDocumentVersionStore implements DocumentVersionStore {

    private final Map<String, NavigableMap<Long, Set<String>>> versions = new HashMap<>();
    private final Map<String, Set<Long>> withdrawnVersions = new HashMap<>();

    @Override
    public synchronized void record(String documentId, long version, Set<String> chunkIds) {
        requireDocumentId(documentId);
        requireVersion(version);
        Objects.requireNonNull(chunkIds, "chunkIds");
        Set<String> snapshot = new HashSet<>(chunkIds);
        snapshot.forEach(chunkId -> requireText(chunkId, "chunkId"));
        versions.computeIfAbsent(documentId, key -> new TreeMap<>())
                .put(version, Set.copyOf(snapshot));
    }

    @Override
    public synchronized Optional<Set<String>> chunkIds(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        NavigableMap<Long, Set<String>> documentVersions = versions.get(documentId);
        return documentVersions == null
                ? Optional.empty()
                : Optional.ofNullable(documentVersions.get(version));
    }

    @Override
    public synchronized Optional<Set<String>> chunkIdsBefore(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        NavigableMap<Long, Set<String>> documentVersions = versions.get(documentId);
        if (documentVersions == null) {
            return Optional.empty();
        }
        Map.Entry<Long, Set<String>> previous = documentVersions.lowerEntry(version);
        return previous == null ? Optional.empty() : Optional.of(previous.getValue());
    }

    @Override
    public synchronized OptionalLong latestVersion(String documentId) {
        requireDocumentId(documentId);
        NavigableMap<Long, Set<String>> documentVersions = versions.get(documentId);
        if (documentVersions == null || documentVersions.isEmpty()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(documentVersions.lastKey());
    }

    @Override
    public synchronized void markWithdrawn(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        withdrawnVersions.computeIfAbsent(documentId, key -> new HashSet<>()).add(version);
    }

    @Override
    public synchronized boolean isWithdrawn(String documentId, long version) {
        requireDocumentId(documentId);
        requireVersion(version);
        Set<Long> withdrawn = withdrawnVersions.get(documentId);
        return withdrawn != null && withdrawn.contains(version);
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
