package com.rerag.service.retrieval;

import java.util.List;

/**
 * Optional second-stage reranking port. Implementations return candidates in their preferred
 * order; when candidates outnumber {@code limit}, returning the top {@code limit} entries is
 * complete. Otherwise the result should contain every supplied candidate. Any failure, empty or
 * incomplete result, duplicate, unknown chunk ID or altered metadata is reported as a
 * {@link RuntimeException} or rejected by the caller, which then falls back to the fused retrieval
 * order.
 */
public interface Reranker {

    default List<EvidenceHit> rerank(EvidenceQuery query, List<EvidenceHit> candidates) {
        return rerank(query.request().question(), candidates, query.request().limit());
    }

    List<EvidenceHit> rerank(String query, List<EvidenceHit> candidates, int limit);
}
