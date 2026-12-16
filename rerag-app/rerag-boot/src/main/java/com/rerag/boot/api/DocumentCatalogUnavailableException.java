package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * The version was published to the index but the catalog write failed.
 *
 * <p>For a newly written version the service rolls it back before throwing this, so it is neither
 * answerable nor manageable. The rollback goes through {@code IngestService.withdraw}, which marks
 * that version withdrawn; a retry must therefore use a higher version. An idempotent replay is not
 * rolled back because it did not change index state.
 *
 * <p>Known limitation: when a new version had already replaced chunks shared with an older
 * version, the rollback cannot restore the older version's answerability automatically; publish a
 * higher version to recover it. Concurrent uploads are not serialized.
 */
public final class DocumentCatalogUnavailableException extends ReragException {

    public static final String ERROR_CODE = "RERAG_DOCUMENT_CATALOG_UNAVAILABLE";

    public DocumentCatalogUnavailableException(Throwable cause) {
        super(ERROR_CODE, "The document catalog is temporarily unavailable", cause);
    }
}
