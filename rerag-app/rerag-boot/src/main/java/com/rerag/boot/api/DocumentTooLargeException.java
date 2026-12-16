package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * Uploaded document content exceeds the 2 MiB ingestion limit and is reported as 413 Payload Too
 * Large (the request body is too large). The client gets the shared request-invalid code and a
 * message that does not echo the payload.
 */
public final class DocumentTooLargeException extends ReragException {

    public DocumentTooLargeException() {
        super(ApiErrorCodes.REQUEST_INVALID, "Document is too large");
    }
}
