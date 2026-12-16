package com.rerag.boot.api;

import com.rerag.common.ReragException;

/** No ingest service or document catalog is configured, so the document endpoints fail closed. */
public final class IngestionUnavailableException extends ReragException {

    public static final String ERROR_CODE = "RERAG_INGEST_UNAVAILABLE";

    public IngestionUnavailableException() {
        super(ERROR_CODE, "Document ingestion is not configured");
    }
}
