package com.rerag.service.ingest;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Remembers the complete chunk-id snapshot published for each document version. Version snapshots
 * are needed to withdraw rows that disappeared in a newer version and to resolve a withdrawal
 * after an ingest process restart. It also records which versions were withdrawn so a replay at
 * the same version can be rejected with a stable code instead of only failing at the index.
 * The production implementation will persist this in PostgreSQL;
 * {@link InMemoryDocumentVersionStore} is a process-local reference only.
 *
 * <p>Known limitation: withdrawal marks the version but keeps its snapshot; there is no deletion
 * audit trail or actor recorded here.
 */
public interface DocumentVersionStore {
    /** Records (or replaces) the chunk ids published for one document version. */
    void record(String documentId, long version, Set<String> chunkIds);

    /** Returns the snapshot for exactly this version, or empty when it was never recorded. */
    Optional<Set<String>> chunkIds(String documentId, long version);

    /** Returns the highest recorded version below {@code version}, or empty when there is none. */
    Optional<Set<String>> chunkIdsBefore(String documentId, long version);

    /** Returns the highest recorded version for the document, or empty when none was recorded. */
    OptionalLong latestVersion(String documentId);

    /**
     * Marks one version as withdrawn. Its chunk-id snapshot is retained so a later withdrawal is
     * still resolvable; the marker only blocks a replay at the same version.
     */
    void markWithdrawn(String documentId, long version);

    /** Returns whether this exact version was withdrawn. */
    boolean isWithdrawn(String documentId, long version);
}
