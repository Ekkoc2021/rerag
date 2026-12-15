package com.rerag.service.retrieval;

import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/** Process-local exact-lookup reference. Each instance starts empty and orders ties by chunk ID. */
public final class InMemoryEvidenceIndex implements EvidenceRetriever, ChunkIndexWriter {
    private final NavigableMap<String, Entry> byChunkId = new TreeMap<>();

    // A null chunk is a tombstone: retain its version, not the withdrawn data.
    private record Entry(long version, IndexedChunk chunk) {}

    @Override
    public synchronized void upsert(IndexedChunk chunk) {
        EvidenceHit hit = chunk.hit();
        Entry previous = byChunkId.get(hit.chunkId());
        if (previous == null || hit.documentVersion() > previous.version()) {
            byChunkId.put(hit.chunkId(), new Entry(hit.documentVersion(), chunk));
            return;
        }
        if (hit.documentVersion() == previous.version() && previous.chunk() != null && !previous.chunk().equals(chunk)) {
            throw new IllegalArgumentException("Conflicting evidence for " + hit.chunkId() + " version " + hit.documentVersion());
        }
        // Stale writes, identical retries and replays at a tombstone's version are no-ops.
    }

    @Override
    public synchronized void withdraw(String chunkId, long documentVersion) {
        RetrievalChecks.requireText(chunkId, "chunkId");
        RetrievalChecks.requirePositive(documentVersion, "documentVersion");
        Entry previous = byChunkId.get(chunkId);
        if (previous == null || documentVersion >= previous.version()) {
            byChunkId.put(chunkId, new Entry(documentVersion, null));
        }
    }

    @Override
    public synchronized List<EvidenceHit> search(EvidenceQuery query) {
        EvidenceQuery.Request request = query.request();
        if (request.productCode() == null) {
            throw new UnsupportedOperationException("The in-memory index requires an exact product code");
        }
        if (query.grantedSpaces().isEmpty()) {
            return List.of();
        }
        return byChunkId.values().stream()
                .map(Entry::chunk)
                .filter(Objects::nonNull)
                .filter(chunk -> query.grantedSpaces().contains(chunk.space()))
                .filter(chunk -> applies(chunk, request))
                .limit(request.limit())
                .map(IndexedChunk::hit)
                .toList();
    }

    private static boolean applies(IndexedChunk chunk, EvidenceQuery.Request request) {
        return chunk.productCode().equals(request.productCode())
                && chunk.region().equals(request.region())
                && chunk.channel().equals(request.channel())
                && !request.asOf().isBefore(chunk.validFrom())
                && (chunk.validUntil() == null || request.asOf().isBefore(chunk.validUntil()));
    }
}
