package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Construct on the server from caller input and the independently resolved authorization scope. */
public record EvidenceQuery(Request request, Set<String> grantedSpaces, String documentId) {
    public EvidenceQuery(Request request, Set<String> grantedSpaces) {
        this(request, grantedSpaces, null);
    }

    /** Only this space contains reviewed Markdown heading paths, never business filenames. */
    public boolean useHeadings() {
        return grantedSpaces.equals(Set.of("course"));
    }

    public boolean acceptsDocument(String chunkId) {
        return documentId == null || chunkId.startsWith(documentId + ":");
    }

    public EvidenceQuery {
        Objects.requireNonNull(request, "request");
        if (documentId != null && !documentId.matches("[A-Za-z0-9_.-]{1,128}")) {
            throw new IllegalArgumentException("Invalid document filter");
        }
        grantedSpaces = Set.copyOf(grantedSpaces);
        grantedSpaces.forEach(space -> RetrievalChecks.requireText(space, "granted space"));
    }

    /**
     * Caller-supplied search criteria. Every query dimension must be present and equal on a hit;
     * an empty dimension map applies no dimension filter (only authorization, withdrawal and
     * validity filtering remain).
     */
    public record Request(String question, Map<String, String> dimensions, Instant asOf, int limit) {
        public Request {
            RetrievalChecks.requireText(question, "question");
            dimensions = Dimensions.of(dimensions);
            Objects.requireNonNull(asOf, "asOf");
            RetrievalChecks.requirePositive(limit, "limit");
        }
    }
}
