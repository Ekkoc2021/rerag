package com.rerag.service.context;

import com.rerag.common.ReragException;

/**
 * Typed failure from an external context/memory/compression adapter. Messages never include the
 * configured API key, request headers or raw response body; retryable classifies 429/5xx and
 * transport timeouts so callers can decide how to degrade.
 */
public final class ExternalContextException extends ReragException {

    public static final String ERROR_CODE = "RERAG_CONTEXT_EXTERNAL_FAILED";

    private final Integer httpStatus;
    private final boolean retryable;

    public ExternalContextException(String message, Integer httpStatus, boolean retryable,
                                    Throwable cause) {
        super(ERROR_CODE, message, cause);
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public static ExternalContextException invalidResponse(String message) {
        return new ExternalContextException(message, null, false, null);
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return retryable;
    }

    public boolean isUnsupportedEndpoint() {
        return httpStatus != null && (httpStatus == 404 || httpStatus == 405);
    }
}
