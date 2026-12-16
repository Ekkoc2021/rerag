package com.rerag.boot.api;

import com.rerag.common.ReragException;

/**
 * The trace id is unknown, or it belongs to another identity. Both cases deliberately use the same
 * 404 so the endpoint does not reveal whether a trace exists at all.
 */
public final class TraceNotFoundException extends ReragException {

    public static final String ERROR_CODE = "RERAG_TRACE_NOT_FOUND";

    public TraceNotFoundException() {
        super(ERROR_CODE, "Trace not found");
    }
}
