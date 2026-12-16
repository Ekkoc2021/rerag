package com.rerag.service.ingest;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Remembers the complete chunk-id snapshot published for each document version. Version snapshots
 * are needed to withdraw rows that disappeared in a newer version and to resolve a withdrawal
 * after an ingest process restart. The production implementation will persist this in PostgreSQL;
 * {@link InMemoryDocumentVersionStore} is a process-local reference only.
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
}
