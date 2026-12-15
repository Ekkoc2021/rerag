package com.rerag.service.retrieval;

import java.util.List;

/** Online read port. Apply authorization and applicability before selecting any candidates. */
public interface EvidenceRetriever {
    /**
     * Returns an immutable, ordered snapshot limited to eligible evidence. An empty grant set
     * grants no access at all (fail-closed), not an unfiltered search. Unsupported filters or
     * search modes must throw instead of silently relaxing the query.
     */
    List<EvidenceHit> search(EvidenceQuery query);
}
