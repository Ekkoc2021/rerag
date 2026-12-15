package com.rerag.service.reasoning.testsupport;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Test double that simulates an index that was not updated yet: the first search misses, later
 * searches delegate to the real retriever. Every query is recorded.
 */
public final class MissOnceThenDelegateEvidenceRetrieverTestDouble implements EvidenceRetriever {

    private final EvidenceRetriever delegate;
    private final List<EvidenceQuery> queries = new ArrayList<>();
    private boolean missed;

    public MissOnceThenDelegateEvidenceRetrieverTestDouble(EvidenceRetriever delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public synchronized List<EvidenceHit> search(EvidenceQuery query) {
        queries.add(query);
        if (!missed) {
            missed = true;
            return List.of();
        }
        return delegate.search(query);
    }

    public int searchCount() {
        return queries.size();
    }

    public List<EvidenceQuery> queries() {
        return List.copyOf(queries);
    }
}
