package com.rerag.service.wiki;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One Wiki/online-docs page as returned by a {@link WikiSource}.
 *
 * <p>The page ID is trimmed and restricted to {@code [A-Za-z0-9_-]{1,64}}, the same resource-id
 * alphabet used by other configured sources. Keeping the alphabet narrow makes
 * {@code prefix + "-" + pageId} a safe, stable document ID and {@code pageId + ".md"} a safe
 * filename without escaping. Page IDs outside the alphabet are rejected instead of encoded so a
 * malformed page cannot silently change identity between fetches.
 *
 * <p>{@code title} defaults to an empty string and {@code content} is kept verbatim (a delete
 * marker or an invalid page may omit it; the sync service rejects blank content for live pages).
 * {@code updatedAt} is required because the sync service derives the document version from it.
 * The scope fields ({@code knowledgeSpace}, {@code dimensions}, {@code validFrom},
 * {@code validUntil}, {@code trustLevel}) are optional per page: a null value falls back to the
 * source defaults configured in {@link WikiProperties}, while a non-null value must be valid and
 * overrides the default. Dimension entries override matching default keys; other defaults remain.
 * Values are otherwise kept as supplied so the sync service can report per-page validation errors
 * without aborting the batch.
 */
public record WikiPage(String pageId, String title, String content, Instant updatedAt,
                       boolean deleted, String knowledgeSpace, Map<String, String> dimensions,
                       Instant validFrom, Instant validUntil, TrustLevel trustLevel) {

    private static final Pattern PAGE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public WikiPage {
        String strippedId = Objects.requireNonNull(pageId, "pageId").strip();
        if (!PAGE_ID.matcher(strippedId).matches()) {
            throw new IllegalArgumentException(
                    "pageId must match [A-Za-z0-9_-]{1,64}: " + pageId);
        }
        pageId = strippedId;
        title = title == null ? "" : title.strip();
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (dimensions != null) {
            dimensions = Collections.unmodifiableMap(new LinkedHashMap<>(dimensions));
        }
    }
}
