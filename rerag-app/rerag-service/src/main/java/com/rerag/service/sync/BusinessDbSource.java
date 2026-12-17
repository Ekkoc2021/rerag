package com.rerag.service.sync;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Read port for a configured business table or read-only SELECT query. */
public interface BusinessDbSource {

    /**
     * Reads rows from the configured source. When {@code since} is non-null and the source has an
     * {@code updatedAtColumn}, only rows whose updated column is strictly greater than {@code since}
     * are returned; otherwise a full read is performed. The cursor is not persisted by the sync
     * service yet, and a partial incremental result must not be published directly as a full
     * snapshot. Implementations should enforce the configured query timeout and row limit.
     */
    List<Map<String, Object>> fetchRows(BusinessDbSourceConfig sourceConfig, Instant since);
}
