package com.rerag.service.wiki;

import com.rerag.common.ReragException;

/**
 * Typed Wiki transport, response or page-sync failure. Like the parser client exception it keeps
 * an optional HTTP status and a retryable classification (429, 5xx and connection failures).
 * Messages never include the configured token or raw response bodies.
 */
public final class WikiSyncException extends ReragException {

    public static final String ERROR_CODE_UNAVAILABLE = "RERAG_WIKI_UNAVAILABLE";
    public static final String ERROR_CODE_HTTP = "RERAG_WIKI_HTTP_ERROR";
    public static final String ERROR_CODE_RESPONSE = "RERAG_WIKI_RESPONSE_INVALID";
    public static final String ERROR_CODE_PAGE = "RERAG_WIKI_PAGE_ERROR";

    private final Integer httpStatus;
    private final boolean retryable;

    public WikiSyncException(String code, String message) {
        this(code, message, null, false, null);
    }

    public WikiSyncException(String code, String message, Throwable cause) {
        this(code, message, null, false, cause);
    }

    public WikiSyncException(String code, String message, Integer httpStatus,
                             boolean retryable, Throwable cause) {
        super(code, message, cause);
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    /** HTTP status of the failed response, or null for connection, decoding and page failures. */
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
