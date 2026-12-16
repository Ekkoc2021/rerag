package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * The requested document version does not exist, or it exists in a space the caller was not
 * granted. Both cases deliberately use the same 404 so the endpoint does not leak whether another
 * space holds the document.
 */
public final class DocumentNotFoundException extends ReragException {

    public static final String ERROR_CODE = "RERAG_DOCUMENT_NOT_FOUND";

    public DocumentNotFoundException(String documentId) {
        super(ERROR_CODE, "Document not found: " + documentId);
    }
}
