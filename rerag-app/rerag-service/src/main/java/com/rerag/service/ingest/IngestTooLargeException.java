package com.rerag.service.ingest;

/**
 * The document body exceeds the 2 MiB ingestion limit. This is a separate type from other input
 * policy failures so the HTTP layer maps it to 413 Payload Too Large without matching messages.
 */
public final class IngestTooLargeException extends IllegalArgumentException {

    public IngestTooLargeException(String message) {
        super(message);
    }
}
