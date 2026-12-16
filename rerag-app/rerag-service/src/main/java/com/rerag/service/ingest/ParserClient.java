package com.rerag.service.ingest;

import java.util.List;

/** Port for the Python parser/chunker service. Implementations must not mutate the index. */
public interface ParserClient {
    List<ParsedChunk> parse(String documentId, String filename, String content);
}
