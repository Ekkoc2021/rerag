package com.rerag.service.ingest;

import com.rerag.common.ReragException;

/**
 * Typed failure raised while calling or decoding the parser service. HTTP failures retain their
 * status code; retryable classification covers 503, 429 and connection failures.
 */
public final class ParserClientException extends ReragException {

    public static final String ERROR_CODE_UNAVAILABLE = "RERAG_PARSER_UNAVAILABLE";
    public static final String ERROR_CODE_HTTP = "RERAG_PARSER_HTTP_ERROR";
    public static final String ERROR_CODE_RESPONSE = "RERAG_PARSER_RESPONSE_INVALID";

    private final Integer httpStatus;
    private final boolean retryable;

    public ParserClientException(String code, String message) {
        this(code, message, null, false, null);
    }

    public ParserClientException(String code, String message, Throwable cause) {
        this(code, message, null, false, cause);
    }

    public ParserClientException(String code, String message, Integer httpStatus,
                                 boolean retryable, Throwable cause) {
        super(code, message, cause);
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    /** HTTP status of the failed response, or null for connection and decoding failures. */
    public Integer getHttpStatus() {
        return httpStatus;
    }

    public Integer getStatusCode() {
        return httpStatus;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
