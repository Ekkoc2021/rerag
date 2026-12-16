package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * Ingestion rejected the document because it violates a content policy (for example an unsupported
 * extension or the parser's chunk contract). The internal reason stays in the log boundary; the
 * client gets the stable request-invalid code. Exceeding the 2 MiB limit is a 413 Payload Too Large
 * response instead.
 */
public final class InvalidIngestionRequestException extends ReragException {

    public InvalidIngestionRequestException() {
        super(ApiErrorCodes.REQUEST_INVALID, "Request violates document ingestion constraints");
    }
}
