package com.rerag.service.retrieval;

import com.rerag.common.ReragException;

/**
 * A retrieval backend could not serve a query. The online path must fail the request instead of
 * treating the missing data as "no evidence", because an unavailable index is an operational
 * failure, not a knowledge-base answer. Callers should surface this as a temporary service error
 * without echoing the backend's internal message.
 */
public final class RetrievalUnavailableException extends ReragException {

    public static final String ERROR_CODE = "RERAG_RETRIEVAL_UNAVAILABLE";

    public RetrievalUnavailableException(String message, Throwable cause) {
        super(ERROR_CODE, message, cause);
    }
}
