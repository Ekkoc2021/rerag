package com.rerag.service.retrieval;

import com.rerag.common.ReragException;

/** Typed failure from the HTTP reranking adapter (transport, non-2xx or malformed response). */
public final class RerankException extends ReragException {

    public static final String ERROR_CODE = "RERAG_RERANK_FAILED";

    public RerankException(String message, Throwable cause) {
        super(ERROR_CODE, message, cause);
    }
}
