package com.rerag.service.retrieval;

import com.rerag.common.ReragException;

/** Typed failure from an embedding provider or from validating embeddings during writes. */
public class EmbeddingException extends ReragException {

    public static final String ERROR_CODE = "RERAG_EMBEDDING_FAILED";

    public EmbeddingException(String message, Throwable cause) {
        super(ERROR_CODE, message, cause);
    }

    protected EmbeddingException(String code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
