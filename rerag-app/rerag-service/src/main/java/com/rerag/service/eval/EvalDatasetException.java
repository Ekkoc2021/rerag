package com.rerag.service.eval;

/** Raised when an evaluation dataset file is malformed or violates the dataset contract. */
public class EvalDatasetException extends RuntimeException {

    public EvalDatasetException(String message) {
        super(message);
    }

    public EvalDatasetException(String message, Throwable cause) {
        super(message, cause);
    }
}
