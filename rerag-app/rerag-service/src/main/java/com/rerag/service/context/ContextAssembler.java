package com.rerag.service.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Merges candidate context items, deduplicates by id (preferring the higher-priority source) and
 * trims to the configured token budgets. Source priority is fixed as RECENT, SUMMARY, RECALLED,
 * EXTERNAL so lower-priority sources are dropped first when the total budget is exhausted. The
 * current question is never accepted as an item and never enters the bundle; only historical
 * context is rendered for the rewriter.
 *
 * <p>The fingerprint hashes the sorted selected item identities (source, id, seq, provider and
 * text hash), the provider set and the summary version. It is deterministic for a given bundle.
 */
public final class ContextAssembler {

    static final int PRIORITY_RECENT = 100;
    static final int PRIORITY_SUMMARY = 80;
    static final int PRIORITY_RECALLED = 60;
    static final int PRIORITY_EXTERNAL = 40;

    private final TokenEstimator tokenEstimator;
    private final ContextProperties properties;

    public ContextAssembler(TokenEstimator tokenEstimator, ContextProperties properties) {
        this.tokenEstimator = Objects.requireNonNull(tokenEstimator, "tokenEstimator");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public ContextBundle assemble(List<ContextItem> candidates, String summaryVersion) {
        return assemble(candidates, summaryVersion, false, null);
    }

    public ContextBundle assemble(List<ContextItem> candidates, String summaryVersion,
                                  boolean degraded, String degradedReason) {
        List<ContextItem> deduped = dedupe(candidates);
        int remaining = properties.totalMaxTokens();
        List<ContextItem> recent = selectRecent(deduped, remaining);
        remaining -= totalTokens(recent);
        List<ContextItem> summary = selectOther(deduped, ContextSource.SUMMARY,
                Math.min(properties.summaryMaxTokens(), remaining));
        remaining -= totalTokens(summary);
        List<ContextItem> recalled = selectOther(deduped, ContextSource.RECALLED,
                Math.min(properties.recallMaxTokens(), remaining));
        remaining -= totalTokens(recalled);
        List<ContextItem> external = selectOther(deduped, ContextSource.EXTERNAL, remaining);
        List<ContextItem> selected = new ArrayList<>(recent.size() + summary.size()
                + recalled.size() + external.size());
        selected.addAll(recent);
        selected.addAll(summary);
        selected.addAll(recalled);
        selected.addAll(external);
        List<ContextItem> immutable = List.copyOf(selected);
        String fingerprint = fingerprint(immutable, summaryVersion);
        return new ContextBundle(immutable, degraded, degradedReason, summaryVersion,
                fingerprint, totalTokens(immutable), strategy(immutable));
    }

    private List<ContextItem> dedupe(List<ContextItem> candidates) {
        Objects.requireNonNull(candidates, "candidates");
        Map<String, ContextItem> byId = new LinkedHashMap<>();
        for (ContextItem candidate : candidates) {
            if (candidate == null || candidate.text().isBlank()) {
                continue;
            }
            ContextItem existing = byId.get(candidate.id());
            if (existing == null || preferred(candidate, existing)) {
                byId.put(candidate.id(), candidate);
            }
        }
        return List.copyOf(byId.values());
    }

    private static boolean preferred(ContextItem candidate, ContextItem existing) {
        int candidateRank = sourceRank(candidate.source());
        int existingRank = sourceRank(existing.source());
        if (candidateRank != existingRank) {
            return candidateRank > existingRank;
        }
        return candidate.priority() > existing.priority();
    }

    private static int sourceRank(ContextSource source) {
        return switch (source) {
            case RECENT -> 4;
            case SUMMARY -> 3;
            case RECALLED -> 2;
            case EXTERNAL -> 1;
        };
    }

    private List<ContextItem> selectRecent(List<ContextItem> items, int remaining) {
        if (remaining <= 0 || properties.recentWindowMessages() == 0
                || properties.recentWindowTokens() == 0) {
            return List.of();
        }
        List<ContextItem> newestFirst = items.stream()
                .filter(item -> item.source() == ContextSource.RECENT)
                .sorted(Comparator.comparingLong((ContextItem item) ->
                                item.seq() == null ? Long.MIN_VALUE : item.seq()).reversed()
                        .thenComparing(ContextItem::createdAt, Comparator.reverseOrder()))
                .toList();
        int sourceBudget = Math.min(properties.recentWindowTokens(), remaining);
        int used = 0;
        List<ContextItem> selectedNewestFirst = new ArrayList<>();
        for (ContextItem item : newestFirst) {
            if (selectedNewestFirst.size() >= properties.recentWindowMessages()) {
                break;
            }
            int tokens = itemTokens(item);
            if (used + tokens > sourceBudget) {
                break;
            }
            selectedNewestFirst.add(item);
            used += tokens;
        }
        List<ContextItem> ascending = new ArrayList<>(selectedNewestFirst);
        ascending.sort(Comparator.comparingLong((ContextItem item) ->
                        item.seq() == null ? Long.MIN_VALUE : item.seq())
                .thenComparing(ContextItem::createdAt));
        return List.copyOf(ascending);
    }

    private List<ContextItem> selectOther(List<ContextItem> items, ContextSource source,
                                          int budget) {
        if (budget <= 0) {
            return List.of();
        }
        List<ContextItem> ordered = new ArrayList<>(items.stream()
                .filter(item -> item.source() == source)
                .toList());
        ordered.sort(Comparator.comparingInt(ContextItem::priority).reversed());
        int used = 0;
        List<ContextItem> selected = new ArrayList<>();
        for (ContextItem item : ordered) {
            int tokens = itemTokens(item);
            if (used + tokens > budget) {
                continue;
            }
            selected.add(item);
            used += tokens;
        }
        return List.copyOf(selected);
    }

    private int itemTokens(ContextItem item) {
        int estimated = tokenEstimator.estimate(item.text());
        int reported = item.tokenEstimate();
        return Math.max(estimated, reported);
    }

    private int totalTokens(List<ContextItem> items) {
        int total = 0;
        for (ContextItem item : items) {
            total += itemTokens(item);
        }
        return total;
    }

    private static String strategy(List<ContextItem> items) {
        if (items.isEmpty()) {
            return "empty";
        }
        List<String> parts = new ArrayList<>();
        if (contains(items, ContextSource.RECENT)) {
            parts.add("recent");
        }
        if (contains(items, ContextSource.SUMMARY)) {
            parts.add("summary");
        }
        if (contains(items, ContextSource.RECALLED)) {
            parts.add("recall");
        }
        if (contains(items, ContextSource.EXTERNAL)) {
            parts.add("external");
        }
        return String.join("+", parts);
    }

    private static boolean contains(List<ContextItem> items, ContextSource source) {
        return items.stream().anyMatch(item -> item.source() == source);
    }

    private static String fingerprint(List<ContextItem> items, String summaryVersion) {
        StringBuilder canonical = new StringBuilder();
        canonical.append("summary=").append(summaryVersion == null ? "" : summaryVersion)
                .append('\n');
        List<String> providers = items.stream()
                .map(ContextItem::provider)
                .distinct()
                .sorted()
                .toList();
        canonical.append("providers=").append(String.join(",", providers)).append('\n');
        List<ContextItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingInt((ContextItem item) -> sourceRank(item.source()))
                .thenComparing(ContextItem::id)
                .thenComparingLong(item -> item.seq() == null ? Long.MIN_VALUE : item.seq()));
        for (ContextItem item : sorted) {
            canonical.append(item.source().name()).append('|')
                    .append(item.id()).append('|')
                    .append(item.seq() == null ? "" : item.seq()).append('|')
                    .append(item.provider()).append('|')
                    .append(ContextHashing.sha256Hex(item.text())).append('\n');
        }
        return ContextHashing.sha256Hex(canonical.toString());
    }
}
