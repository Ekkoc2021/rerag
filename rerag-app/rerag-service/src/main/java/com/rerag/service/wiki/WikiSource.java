package com.rerag.service.wiki;

import java.time.Instant;
import java.util.List;

/**
 * Read port for a Wiki or online-docs system. Implementations return pages updated since the
 * supplied cursor, including delete markers when {@code includeDeleted} is true so the sync
 * service can withdraw documents that disappeared from the source.
 *
 * <p>The port is intentionally tiny: page content is carried inline by {@link WikiPage} and list
 * responses are expected to include it. The cursor is not persisted by this feature yet; callers
 * supply it (for example {@link Instant#EPOCH} for an initial sync). Implementations should map
 * transport and contract failures to {@link WikiSyncException}.
 */
public interface WikiSource {

    /**
     * Returns pages whose source timestamp is at or after {@code since}. A deleted page is
     * represented by a {@link WikiPage#deleted()} marker; its content may be null.
     */
    List<WikiPage> fetchUpdatedSince(Instant since, boolean includeDeleted);
}
