package com.rerag.service.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Test-only reranker that reorders candidates by scripted chunk IDs and records calls. */
public final class ScriptedReranker implements Reranker {

    public record Call(String query, List<EvidenceHit> candidates, int limit) {
    }

    private final List<String> order;
    private final RuntimeException failure;
    private final List<Call> calls = new ArrayList<>();

    private ScriptedReranker(List<String> order, RuntimeException failure) {
        this.order = order == null ? null : List.copyOf(order);
        this.failure = failure;
    }

    public static ScriptedReranker ordering(String... chunkIds) {
        return new ScriptedReranker(List.of(chunkIds), null);
    }

    public static ScriptedReranker failing(RuntimeException failure) {
        return new ScriptedReranker(null, failure);
    }

    @Override
    public List<EvidenceHit> rerank(String query, List<EvidenceHit> candidates, int limit) {
        calls.add(new Call(query, List.copyOf(candidates), limit));
        if (failure != null) {
            throw failure;
        }
        if (order == null) {
            return candidates.stream().limit(limit).toList();
        }
        Map<String, EvidenceHit> byId = new LinkedHashMap<>();
        candidates.forEach(candidate -> byId.put(candidate.chunkId(), candidate));
        List<EvidenceHit> result = new ArrayList<>();
        for (String chunkId : order) {
            EvidenceHit hit = byId.get(chunkId);
            if (hit == null) {
                throw new IllegalStateException("Scripted order references unknown chunk " + chunkId);
            }
            result.add(hit);
            if (result.size() == limit) {
                break;
            }
        }
        return result;
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }
}
