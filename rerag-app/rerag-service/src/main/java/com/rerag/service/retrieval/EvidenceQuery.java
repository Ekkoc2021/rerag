package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/** Construct on the server from caller input and the independently resolved authorization scope. */
public record EvidenceQuery(Request request, Set<String> grantedSpaces) {
    public EvidenceQuery {
        Objects.requireNonNull(request, "request");
        grantedSpaces = Set.copyOf(grantedSpaces);
        grantedSpaces.forEach(space -> RetrievalChecks.requireText(space, "granted space"));
    }

    /** Caller-supplied search criteria. A null product code denotes a free-text query. */
    public record Request(String question, String productCode, String region, String channel,
                          Instant asOf, int limit) {
        public Request {
            RetrievalChecks.requireText(question, "question");
            if (productCode != null) {
                RetrievalChecks.requireText(productCode, "productCode");
            }
            RetrievalChecks.requireText(region, "region");
            RetrievalChecks.requireText(channel, "channel");
            Objects.requireNonNull(asOf, "asOf");
            RetrievalChecks.requirePositive(limit, "limit");
        }
    }
}
