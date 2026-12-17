package com.rerag.service.retrieval;

/** Typed failure when an embedding's length does not match the configured vector dimensions. */
public final class EmbeddingDimensionMismatchException extends EmbeddingException {

    public static final String ERROR_CODE = "RERAG_EMBEDDING_DIMENSION_MISMATCH";

    public EmbeddingDimensionMismatchException(int expected, int actual) {
        super(ERROR_CODE, "Embedding dimension mismatch: expected " + expected
                + " but got " + actual, null);
    }
}
