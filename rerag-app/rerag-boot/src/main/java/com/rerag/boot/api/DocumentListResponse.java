package com.rerag.boot.api;

import java.util.List;
import java.util.Objects;

/**
 * Listing envelope. An authorized knowledge space with no documents returns an empty list with
 * 200, the same shape as any other empty result; the API does not distinguish "unknown space" from
 * "known but empty" to authorized callers.
 */
public record DocumentListResponse(List<DocumentSummaryResponse> documents) {

    public DocumentListResponse {
        documents = List.copyOf(Objects.requireNonNull(documents, "documents"));
    }
}
