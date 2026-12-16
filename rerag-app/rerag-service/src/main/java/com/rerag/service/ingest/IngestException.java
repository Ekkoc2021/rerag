package com.rerag.service.ingest;

import com.rerag.common.ReragException;

/** Typed ingestion failure that callers can distinguish without parsing messages. */
public final class IngestException extends ReragException {

    public static final String ERROR_CODE_VERSION_NOT_FOUND = "RERAG_INGEST_VERSION_NOT_FOUND";
    public static final String ERROR_CODE_VERSION_CONFLICT = "RERAG_INGEST_VERSION_CONFLICT";
    public static final String ERROR_CODE_VERSION_STALE = "RERAG_INGEST_VERSION_STALE";
    public static final String ERROR_CODE_VERSION_WITHDRAWN = "RERAG_INGEST_VERSION_WITHDRAWN";

    public IngestException(String code, String message) {
        super(code, message);
    }

    public IngestException(String code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
