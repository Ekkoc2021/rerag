package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RrfFusionTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void fusesRankedListsByReciprocalRankAndTieBreaksByChunkIdAscending() {
        EvidenceHit a = hit("a");
        EvidenceHit b = hit("b");
        EvidenceHit c = hit("c");

        List<EvidenceHit> fused = RrfFusion.fuse(
                List.of(List.of(a, b), List.of(b, c)), 60);

        // b: 1/62 + 1/61 > a: 1/61 > c: 1/62
        assertThat(fused).extracting(EvidenceHit::chunkId).containsExactly("b", "a", "c");
    }

    @Test
    void equalScoresBreakTiesByChunkIdAscendingRegardlessOfListOrder() {
        EvidenceHit a = hit("a");
        EvidenceHit b = hit("b");
        EvidenceHit c = hit("c");

        assertThat(RrfFusion.fuse(List.of(List.of(c), List.of(a)), 60))
                .extracting(EvidenceHit::chunkId)
                .containsExactly("a", "c");
        assertThat(RrfFusion.fuse(List.of(List.of(b, a), List.of(a, b)), 60))
                .extracting(EvidenceHit::chunkId)
                .containsExactly("a", "b");
    }

    @Test
    void duplicatesCollapseToDistinctHitsPreservingFirstMetadata() {
        EvidenceHit official = new EvidenceHit("dup", 1, "catalog/A#dup", "first",
                java.util.Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, null, TrustLevel.OFFICIAL);
        EvidenceHit duplicate = new EvidenceHit("dup", 2, "catalog/A#dup", "second",
                java.util.Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, null, TrustLevel.EXPERIENCE);
        EvidenceHit other = hit("other");

        List<EvidenceHit> fused = RrfFusion.fuse(
                List.of(List.of(official, other), List.of(duplicate)), 60);

        assertThat(fused).containsExactly(official, other);
    }

    @Test
    void duplicateWithinOneListDoesNotCountTwice() {
        EvidenceHit a = hit("a");
        EvidenceHit b = hit("b");

        List<EvidenceHit> fused = RrfFusion.fuse(
                List.of(List.of(a, a, b)), 60);

        assertThat(fused).containsExactly(a, b);
    }

    @Test
    void configurableKChangesRelativeContribution() {
        EvidenceHit a = hit("a");
        EvidenceHit b = hit("b");
        EvidenceHit c = hit("c");
        // With k=1: b = 1/3 + 1/2 = 0.833, a = 1/2 = 0.5, c = 1/3 = 0.333.
        assertThat(RrfFusion.fuse(List.of(List.of(a, b), List.of(b, c)), 1))
                .extracting(EvidenceHit::chunkId)
                .containsExactly("b", "a", "c");
    }

    private static EvidenceHit hit(String id) {
        return new EvidenceHit(id, 1, "catalog/A#" + id, "price " + id,
                java.util.Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, null, TrustLevel.OFFICIAL);
    }
}
