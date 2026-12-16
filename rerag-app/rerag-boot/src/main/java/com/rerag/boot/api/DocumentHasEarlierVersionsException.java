package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * The caller asked to delete the latest version while earlier versions are still catalogued.
 * Deleting a shared chunk through the newer version would tombstone it for the earlier versions
 * too, so the whole document must be deleted first.
 */
public final class DocumentHasEarlierVersionsException extends ReragException {

    public static final String ERROR_CODE = "RERAG_DOCUMENT_HAS_EARLIER_VERSIONS";

    public DocumentHasEarlierVersionsException(String documentId, long version) {
        super(ERROR_CODE, "Document " + documentId + " version " + version
                + " is the latest and earlier versions exist; delete the whole document first");
    }
}
