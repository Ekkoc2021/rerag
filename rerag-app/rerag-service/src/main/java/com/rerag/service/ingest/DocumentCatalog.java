package com.rerag.service.ingest;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Read-side catalog of the document versions that were successfully ingested. It complements
 * {@link DocumentVersionStore} instead of replacing it:
 *
 * <ul>
 *   <li>{@link DocumentVersionStore} is the ingest journal. It is the source of truth for the
 *       complete chunk-id snapshot of a version, which ingestion needs to withdraw rows removed by
 *       a newer version and to resolve a withdrawal after a restart. It knows nothing about
 *       knowledge spaces or publication time.</li>
 *   <li>This catalog is the discovery view used by the HTTP inspection endpoints. It records the
 *       metadata, knowledge space and publication time that the version store does not hold, so a
 *       listing does not have to scan every version journal entry.</li>
 * </ul>
 *
 * <p>To avoid a second mutable copy of the chunk-id snapshot, {@link #save} accepts the ids that
 * ingestion just published but the reference implementation stores only their count. A persistent
 * adapter should likewise keep metadata, publication time and a count/reference in PostgreSQL and
 * read the authoritative ids from the version table when the full set is ever needed.
 *
 * <p>Known limitations: {@code chunkCount} is the count at publication time, not a live count
 * after a partial withdrawal; no deletion audit trail is kept here; and there is no concurrency
 * lock across the catalog checks and the index publish.
 */
public interface DocumentCatalog {

    /**
     * Records or refreshes one document version. {@code chunkIds} must be the non-empty set that
     * {@link IngestService} just published; the catalog uses it to derive the stored chunk count so
     * callers never have to keep a second copy of the ids.
     */
    void save(DocumentMetadata metadata, Set<String> chunkIds, Instant updatedAt);

    /** Returns the catalog entry for exactly this document version, or empty when absent. */
    Optional<DocumentCatalogEntry> find(String documentId, long version);

    /** Returns the highest recorded version for the document, or empty when the document is absent. */
    Optional<DocumentCatalogEntry> latest(String documentId);

    /** Returns every recorded version in the space, ordered by document id and then version. */
    List<DocumentCatalogEntry> listByKnowledgeSpace(String knowledgeSpace);

    /** Returns every recorded version of one document, ordered by version. */
    List<DocumentCatalogEntry> listByDocument(String documentId);

    /** Removes exactly this version; removing an absent version is a no-op. */
    void remove(String documentId, long version);
}
