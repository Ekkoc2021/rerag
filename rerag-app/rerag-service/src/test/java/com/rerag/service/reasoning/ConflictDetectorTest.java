package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConflictDetectorTest {

    private static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");

    @Test
    void siblingSectionsAreNotAutomaticallyContradictoryWithinAnUnscopedCourseManual() {
        var course = new RequestScope(Map.of(), TODAY, Set.of("course"));
        var fee = section("guide:a", "Handbook/Subscription#L5-L5", "Subscription 89");
        var setup = section("guide:b", "Handbook/Installation#L9-L9", "Installation 150");
        assertThat(ConflictDetector.findConflict(List.of(fee,setup), course)).isEmpty();
        assertThat(ConflictDetector.isConflictPair(fee,setup)).isTrue();
        for (var other : List.of(section("guide:c","Handbook/Subscription#L11-L11","Subscription 99"),
                section("other:d","Handbook/Installation#L9-L9","Subscription 99"),
                section("guide:e","L13-L13","Subscription 99"))) {
            assertThat(ConflictDetector.findConflict(List.of(fee,other),course)).isPresent();
        }
        assertThat(ConflictDetector.findConflict(List.of(fee,setup),
                new RequestScope(Map.of(), TODAY, Set.of("retail")))).isPresent();
    }

    private static EvidenceHit section(String id, String anchor, String text) {
        return new EvidenceHit(id, 1, anchor, text, Map.of(), null, null, TrustLevel.OFFICIAL);
    }
    private static final Instant YESTERDAY = TODAY.minusSeconds(86_400);
    private static final Instant TOMORROW = TODAY.plusSeconds(86_400);
    private static final RequestScope SCOPE = new RequestScope(
            Map.of("product", "A", "region", "GE", "channel", "shop"), TODAY,
            Set.of("retail"));

    @Test
    void aNullStartWindowOverlapsABoundedWindow() {
        var openStart = official("open", null, TOMORROW, "30 GEL");
        var bounded = official("bounded", YESTERDAY, TOMORROW, "40 GEL");

        assertThat(ConflictDetector.findConflict(List.of(openStart, bounded), SCOPE)).isPresent();
    }

    @Test
    void windowsTouchingAtTheBoundaryDoNotOverlap() {
        var earlier = official("earlier", YESTERDAY, TODAY, "30 GEL");
        var later = official("later", TODAY, TOMORROW, "40 GEL");

        assertThat(ConflictDetector.windowsOverlap(earlier, later)).isFalse();
        assertThat(ConflictDetector.windowsOverlap(later, earlier)).isFalse();
        assertThat(ConflictDetector.isConflictPair(earlier, later)).isFalse();
        assertThat(ConflictDetector.findConflict(List.of(earlier, later), SCOPE)).isEmpty();
    }

    @Test
    void theSameChunkAtDifferentVersionsIsAVersionUpgradeNotAConflict() {
        var versionOne = official("shared", 1, YESTERDAY, TOMORROW, "30 GEL");
        var versionTwo = official("shared", 2, YESTERDAY, TOMORROW, "40 GEL");

        assertThat(ConflictDetector.isConflictPair(versionOne, versionTwo)).isFalse();
        assertThat(ConflictDetector.findConflict(List.of(versionOne, versionTwo), SCOPE)).isEmpty();
    }

    @Test
    void mixedAuthorityIsNotAConflictPair() {
        var official = official("official", YESTERDAY, TOMORROW, "30 GEL");
        var experience = experience("experience", YESTERDAY, TOMORROW, "40 GEL");

        assertThat(ConflictDetector.isConflictPair(official, experience)).isFalse();
    }

    @Test
    void identicalTextIsNotAConflictPair() {
        var first = official("first", YESTERDAY, TOMORROW, "30 GEL");
        var second = official("second", YESTERDAY, TOMORROW, "30 GEL");

        assertThat(ConflictDetector.isConflictPair(first, second)).isFalse();
        assertThat(ConflictDetector.findConflict(List.of(first, second), SCOPE)).isEmpty();
    }

    @Test
    void genericDimensionHitsConflictOnlyWhenTheirFullDimensionsMatch() {
        var first = generic("a", "Tbilisi", "gold", "meal", "50 GEL");
        var second = generic("b", "Tbilisi", "gold", "meal", "60 GEL");
        var differentExpense = generic("c", "Tbilisi", "gold", "hotel", "80 GEL");
        var differentCity = generic("d", "Batumi", "gold", "meal", "40 GEL");
        RequestScope travel = new RequestScope(
                Map.of("city", "Tbilisi", "employeeLevel", "gold"), TODAY, Set.of("travel"));

        assertThat(ConflictDetector.isConflictPair(first, second)).isTrue();
        assertThat(ConflictDetector.isConflictPair(first, differentExpense)).isFalse();
        assertThat(ConflictDetector.findConflict(List.of(first, second), travel)).isPresent();
        assertThat(ConflictDetector.findConflict(List.of(first, differentExpense), travel)).isEmpty();
        assertThat(ConflictDetector.findConflict(List.of(first, differentCity), travel)).isEmpty();
    }

    private static EvidenceHit generic(String id, String city, String level, String expense,
                                       String text) {
        return new EvidenceHit(id, 1, "expense#" + id, text,
                Map.of("city", city, "employeeLevel", level, "expenseType", expense),
                YESTERDAY, TOMORROW, TrustLevel.OFFICIAL);
    }

    private static EvidenceHit official(String id, Instant from, Instant until, String text) {
        return official(id, 1, from, until, text);
    }

    private static EvidenceHit official(String id, long version, Instant from, Instant until,
                                        String text) {
        return new EvidenceHit(id, version, "catalog/A#" + id, text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                from, until, TrustLevel.OFFICIAL);
    }

    private static EvidenceHit experience(String id, Instant from, Instant until, String text) {
        return new EvidenceHit(id, 1, "catalog/A#" + id, text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                from, until, TrustLevel.EXPERIENCE);
    }
}
