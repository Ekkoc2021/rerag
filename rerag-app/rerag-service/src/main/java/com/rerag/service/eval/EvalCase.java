package com.rerag.service.eval;

import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One evaluation question and its deterministic expectations.
 *
 * <p>{@code expectedKeywords} are matched against the final answer text as exact, case-sensitive
 * substrings after trimming each entry on load. A case that is expected to answer
 * ({@code shouldRefuse=false}) must declare at least one expected keyword; expected-refusal cases
 * may declare none. {@code expectedCitationDocumentId} matches when a returned citation's
 * {@code chunkId} equals the id or starts with {@code "<id>:"}, which is the production ingestion
 * convention ({@code IngestService} builds {@code documentId + ":" + chunkId}).
 * {@code grantedSpaces} entries are trimmed on load; when absent the runner uses its fixed
 * evaluator grants, when present (even an empty array) it replaces them for this case. Generic
 * cases may provide {@code dimensions} instead of the legacy productCode/region/channel fields;
 * when dimensions are present those legacy fields become optional.
 */
public record EvalCase(String id, EvalCategory category, String question, String productCode,
                       String region, String channel, Instant asOf, List<String> expectedKeywords,
                       String expectedCitationDocumentId, boolean shouldRefuse,
                       RefusalReason expectedRefusalReason, Set<String> grantedSpaces,
                       Map<String, String> dimensions) {

    /** Backward-compatible constructor for legacy cases without generic dimensions. */
    public EvalCase(String id, EvalCategory category, String question, String productCode,
                    String region, String channel, Instant asOf, List<String> expectedKeywords,
                    String expectedCitationDocumentId, boolean shouldRefuse,
                    RefusalReason expectedRefusalReason, Set<String> grantedSpaces) {
        this(id, category, question, productCode, region, channel, asOf, expectedKeywords,
                expectedCitationDocumentId, shouldRefuse, expectedRefusalReason, grantedSpaces,
                null);
    }

    public EvalCase {
        requireText(id, "id");
        requireText(question, "question");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(asOf, "asOf");
        if (dimensions == null) {
            requireText(productCode, "productCode");
            requireText(region, "region");
            requireText(channel, "channel");
        } else {
            dimensions = Dimensions.of(dimensions);
        }
        if (expectedRefusalReason != null && !shouldRefuse) {
            throw new IllegalArgumentException(
                    "expectedRefusalReason requires shouldRefuse=true");
        }
        expectedKeywords = copyKeywords(expectedKeywords);
        if (!shouldRefuse && expectedKeywords.isEmpty()) {
            throw new IllegalArgumentException(
                    "expectedKeywords must contain at least one keyword when shouldRefuse=false");
        }
        if (expectedCitationDocumentId != null && expectedCitationDocumentId.isBlank()) {
            throw new IllegalArgumentException(
                    "expectedCitationDocumentId must not be blank when present");
        }
        grantedSpaces = copySpaces(grantedSpaces);
    }

    private static List<String> copyKeywords(List<String> keywords) {
        if (keywords == null) {
            return List.of();
        }
        List<String> copy = new ArrayList<>(keywords.size());
        for (String keyword : keywords) {
            if (keyword == null) {
                throw new IllegalArgumentException("expectedKeywords must not contain blank values");
            }
            String trimmed = keyword.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("expectedKeywords must not contain blank values");
            }
            copy.add(trimmed);
        }
        return List.copyOf(copy);
    }

    private static Set<String> copySpaces(Set<String> spaces) {
        if (spaces == null) {
            return null;
        }
        Set<String> copy = new LinkedHashSet<>();
        for (String space : spaces) {
            if (space == null) {
                throw new IllegalArgumentException("grantedSpaces must not contain blank values");
            }
            String trimmed = space.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("grantedSpaces must not contain blank values");
            }
            copy.add(trimmed);
        }
        return Collections.unmodifiableSet(copy);
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
