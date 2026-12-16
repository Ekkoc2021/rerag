package com.rerag.service.ingest;

import java.util.List;
import java.util.Objects;

/**
 * One chunk returned by the parser service. The parser owns chunk, heading-path and anchor
 * semantics; ingestion validates blanks and duplicate ids before writing anything.
 */
public record ParsedChunk(String chunkId, String chunkType, List<String> headingPath, String text,
                          String sourceAnchor) {

    public ParsedChunk {
        Objects.requireNonNull(chunkId, "chunkId");
        Objects.requireNonNull(chunkType, "chunkType");
        headingPath = List.copyOf(Objects.requireNonNull(headingPath, "headingPath"));
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(sourceAnchor, "sourceAnchor");
    }
}
