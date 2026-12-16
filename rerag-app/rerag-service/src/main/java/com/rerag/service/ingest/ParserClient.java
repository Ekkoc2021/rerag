package com.rerag.service.ingest;

import java.util.List;

/** Port for the Python parser/chunker service. Implementations must not mutate the index. */
public interface ParserClient {
    List<ParsedChunk> parse(String documentId, String filename, String content);

    /**
     * Parses a PDF and returns chunks with page-local source anchors. Kept as a default method so
     * existing text-only parser implementations and test doubles remain source compatible.
     */
    default List<ParsedChunk> parsePdf(String documentId, String filename, byte[] pdfContent) {
        throw new UnsupportedOperationException("PDF parsing is not supported by this client");
    }
}
