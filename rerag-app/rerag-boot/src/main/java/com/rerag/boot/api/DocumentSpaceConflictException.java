package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * One document id is already catalogued in a different knowledge space. The message deliberately
 * does not name the other space, so a caller who only knows this request cannot learn it.
 */
public final class DocumentSpaceConflictException extends ReragException {

    public static final String ERROR_CODE = "RERAG_DOCUMENT_SPACE_CONFLICT";

    public DocumentSpaceConflictException(String documentId) {
        super(ERROR_CODE, "Document " + documentId
                + " already belongs to another knowledge space");
    }
}
