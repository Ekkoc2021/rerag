package com.rerag.service.retrieval;

/** Citable evidence, independent of engine-specific scores and storage locations. */
public record EvidenceHit(String chunkId, long documentVersion, String sourceAnchor, String text) {
    public EvidenceHit {
        RetrievalChecks.requireText(chunkId, "chunkId");
        RetrievalChecks.requirePositive(documentVersion, "documentVersion");
        RetrievalChecks.requireText(sourceAnchor, "sourceAnchor");
        RetrievalChecks.requireText(text, "text");
    }
}
