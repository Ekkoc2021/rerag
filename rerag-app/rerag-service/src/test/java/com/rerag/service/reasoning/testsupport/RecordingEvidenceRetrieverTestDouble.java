package com.rerag.service.reasoning.testsupport;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Test double that delegates to a real retriever while recording every query. */
public final class RecordingEvidenceRetrieverTestDouble implements EvidenceRetriever {

    private final EvidenceRetriever delegate;
    private final List<EvidenceQuery> queries = new ArrayList<>();

    public RecordingEvidenceRetrieverTestDouble(EvidenceRetriever delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public List<EvidenceHit> search(EvidenceQuery query) {
        queries.add(query);
        return delegate.search(query);
    }

    public int searchCount() {
        return queries.size();
    }

    public List<EvidenceQuery> queries() {
        return List.copyOf(queries);
    }
}
