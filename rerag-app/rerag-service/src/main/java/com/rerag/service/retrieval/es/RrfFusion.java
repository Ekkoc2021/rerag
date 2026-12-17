package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Java-side reciprocal rank fusion over the ranked hit lists of each retrieval leg. Each chunk ID
 * contributes {@code 1 / (k + rank)} per list (rank is 1-based), duplicates collapse to the first
 * metadata seen, and equal scores break deterministically by {@code chunkId} ascending.
 */
final class RrfFusion {

    private RrfFusion() {
    }

    static List<EvidenceHit> fuse(List<List<EvidenceHit>> rankedLists, int k) {
        Objects.requireNonNull(rankedLists, "rankedLists");
        if (k <= 0) {
            throw new IllegalArgumentException("RRF k must be positive");
        }
        Map<String, Scored> byChunkId = new LinkedHashMap<>();
        for (List<EvidenceHit> list : rankedLists) {
            Objects.requireNonNull(list, "ranked list");
            Set<String> seen = new HashSet<>();
            int rank = 0;
            for (EvidenceHit hit : list) {
                Objects.requireNonNull(hit, "hit");
                if (!seen.add(hit.chunkId())) {
                    continue;
                }
                rank++;
                Scored scored = byChunkId.computeIfAbsent(hit.chunkId(),
                        ignored -> new Scored(hit));
                scored.add(1.0 / (k + rank));
            }
        }
        List<Scored> ordered = new ArrayList<>(byChunkId.values());
        ordered.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(scored -> scored.hit.chunkId()));
        List<EvidenceHit> result = new ArrayList<>(ordered.size());
        ordered.forEach(scored -> result.add(scored.hit));
        return List.copyOf(result);
    }

    private static final class Scored {
        private final EvidenceHit hit;
        private double score;

        private Scored(EvidenceHit hit) {
            this.hit = hit;
        }

        private void add(double contribution) {
            score += contribution;
        }

        private double score() {
            return score;
        }

        private EvidenceHit hit() {
            return hit;
        }
    }
}
