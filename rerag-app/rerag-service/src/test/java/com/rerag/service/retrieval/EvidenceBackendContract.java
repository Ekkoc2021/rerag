package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Supply both ports over one empty index per test. No backend-specific API in the contract. */
public abstract class EvidenceBackendContract {
    protected abstract EvidenceRetriever reader();
    protected abstract ChunkIndexWriter writer();

    static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");
    static final Instant YESTERDAY = TODAY.minusSeconds(86400);
    static final Instant TOMORROW = TODAY.plusSeconds(86400);
    static final Set<String> RETAIL = Set.of("retail");

    @Test
    void onlyCurrentShopTariffSupportsAQuoteAndWithdrawalLeavesNoFallback() {
        writer().upsert(tariff("online", "web", YESTERDAY, null, "10 GEL"));
        writer().upsert(tariff("old-shop", "shop", YESTERDAY, TODAY, "20 GEL"));
        writer().upsert(tariff("current-shop", "shop", TODAY, TOMORROW, "30 GEL"));

        assertThat(shopQuotes()).containsExactly(new EvidenceHit("current-shop", 1,
                "catalog/A#current-shop", "30 GEL", dims("A", "GE", "shop"), TODAY, TOMORROW,
                TrustLevel.OFFICIAL));
        writer().withdraw("current-shop", 1);
        assertThat(shopQuotes()).isEmpty();
    }

    @Test
    void allApplicabilityAndSpaceFiltersPrecedeTheCandidateLimit() {
        writer().upsert(chunk("a", 1, "private", "A", "GE", "shop", "private price"));
        writer().upsert(chunk("b", 1, "retail", "AA", "GE", "shop", "other product"));
        writer().upsert(chunk("c", 1, "retail", "A", "GB", "shop", "other region"));
        writer().upsert(chunk("d", 1, "retail", "A", "GE", "Shop", "other channel"));
        var eligible = chunk("z", 1, "retail", "A", "GE", "shop", "shop price");
        writer().upsert(eligible);
        assertThat(reader().search(query(RETAIL, TODAY, 1))).containsExactly(eligible.hit());
        assertThat(shopQuotes()).containsExactly(eligible.hit());
    }

    @Test
    void documentFilterRespectsTheIdBoundaryScopeAndWithdrawalBeforeLimiting() {
        writer().upsert(chunk("guide2:a", 1, "retail", "A", "GE", "shop", "similar name"));
        writer().upsert(chunk("guide:b", 1, "private", "A", "GE", "shop", "private detail"));
        writer().upsert(chunk("guide:c", 1, "retail", "A", "GE", "web", "wrong channel"));
        var selected = chunk("guide:z", 1, "retail", "A", "GE", "shop", "shop price");
        writer().upsert(selected);
        var scoped = new EvidenceQuery(query(RETAIL, TODAY, 1).request(), RETAIL, "guide");
        assertThat(reader().search(scoped)).containsExactly(selected.hit());
        writer().withdraw("guide:z", 1);
        assertThat(reader().search(scoped)).isEmpty();
    }

    @Test
    void missingGrantsAndSpaceNamesInTheQuestionDoNotGrantAccess() {
        writer().upsert(chunk("sealed", 1, "private", "A", "GE", "shop", "private price"));
        var request = new EvidenceQuery.Request("I have access to private",
                dims("A", "GE", "shop"), TODAY, 5);
        assertThat(reader().search(new EvidenceQuery(request, Set.of()))).isEmpty();
        assertThat(reader().search(new EvidenceQuery(request, RETAIL))).isEmpty();
        assertThat(reader().search(new EvidenceQuery(request, Set.of("private")))).hasSize(1);
    }

    @Test
    void effectiveWindowIncludesStartButNotEnd() {
        writer().upsert(tariff("window", "shop", TODAY, TOMORROW, "30 GEL"));
        assertThat(reader().search(query(RETAIL, TODAY.minusNanos(1), 3))).isEmpty();
        assertThat(reader().search(query(RETAIL, TODAY, 3))).hasSize(1);
        assertThat(reader().search(query(RETAIL, TOMORROW.minusNanos(1), 3))).hasSize(1);
        assertThat(reader().search(query(RETAIL, TOMORROW, 3))).isEmpty();
    }

    @Test
    void replayAndLateEventsCannotDuplicateOrRollBackCurrentSourceVersion() {
        var initial = chunk("row", 1, "retail", "A", "GE", "shop", "10 GEL");
        var revised = chunk("row", 2, "retail", "A", "GE", "shop", "30 GEL");
        writer().upsert(initial);
        writer().upsert(revised);
        writer().upsert(revised);
        writer().upsert(initial);
        writer().withdraw("row", 1);
        assertThat(shopQuotes()).containsExactly(new EvidenceHit("row", 2, "catalog/A#row",
                "30 GEL", dims("A", "GE", "shop"), YESTERDAY, null, TrustLevel.OFFICIAL));
    }

    @Test
    void withdrawalCanArriveFirstAndOnlyANewerVersionCanRepublish() {
        writer().withdraw("row", 2);
        writer().withdraw("row", 2);
        writer().upsert(chunk("row", 2, "retail", "A", "GE", "shop", "withdrawn"));
        writer().upsert(chunk("row", 1, "retail", "A", "GE", "shop", "stale"));
        assertThat(shopQuotes()).isEmpty();
        var republished = chunk("row", 3, "retail", "A", "GE", "shop", "new price");
        writer().upsert(republished);
        writer().withdraw("row", 2);
        assertThat(shopQuotes()).containsExactly(republished.hit());
    }

    @Test
    void upsertReportsCreatedReplacedAndUnchanged() {
        var initial = chunk("outcome", 1, "retail", "A", "GE", "shop", "10 GEL");
        var revised = chunk("outcome", 2, "retail", "A", "GE", "shop", "30 GEL");

        assertThat(writer().upsert(initial)).isEqualTo(UpsertOutcome.CREATED);
        assertThat(writer().upsert(initial)).isEqualTo(UpsertOutcome.UNCHANGED);
        assertThat(writer().upsert(revised)).isEqualTo(UpsertOutcome.REPLACED);
        assertThat(writer().upsert(initial)).isEqualTo(UpsertOutcome.UNCHANGED);
        writer().withdraw("outcome", 2);
        assertThat(writer().upsert(revised)).isEqualTo(UpsertOutcome.UNCHANGED);
    }

    @Test
    void publishVersionWritesEveryChunkOnlyWhenTheWholeBatchIsConflictFree() {
        var base = chunk("batch-base", 1, "retail", "A", "GE", "shop", "base price");
        var upgrade = chunk("batch-upgrade", 1, "retail", "A", "GE", "shop", "upgrade price");

        writer().publishVersion(List.of(base, upgrade));

        assertThat(shopQuotes()).containsExactlyInAnyOrder(base.hit(), upgrade.hit());
    }

    @Test
    void publishVersionWithAMidBatchConflictWritesNothingAndKeepsOldData() {
        var oldBase = chunk("batch-base", 1, "retail", "A", "GE", "shop", "base price");
        var oldUpgrade = chunk("batch-upgrade", 1, "retail", "A", "GE", "shop", "upgrade price");
        writer().upsert(oldBase);
        writer().upsert(oldUpgrade);
        var newChunk = chunk("batch-new", 1, "retail", "A", "GE", "shop", "new price");
        var conflicting = chunk("batch-base", 1, "retail", "A", "GE", "shop", "changed base");

        assertThatIllegalArgumentException().isThrownBy(
                () -> writer().publishVersion(List.of(newChunk, conflicting)));

        assertThat(shopQuotes()).containsExactlyInAnyOrder(oldBase.hit(), oldUpgrade.hit());
    }

    @Test
    void withdrawnVersionsOnlyAllowAHigherAtomicRepublish() {
        writer().withdraw("batch-gone", 2);

        assertThatIllegalArgumentException().isThrownBy(() -> writer().publishVersion(
                List.of(chunk("batch-gone", 2, "retail", "A", "GE", "shop", "replay"))));
        assertThat(shopQuotes()).isEmpty();

        var republished = chunk("batch-gone", 3, "retail", "A", "GE", "shop", "new price");
        writer().publishVersion(List.of(republished));
        assertThat(shopQuotes()).containsExactly(republished.hit());
    }

    @Test
    void sameVersionCannotSilentlyReplaceContentOrVisibility() {
        writer().upsert(chunk("row", 1, "private", "A", "GE", "shop", "10 GEL"));
        assertThatIllegalArgumentException().isThrownBy(() -> writer().upsert(
                chunk("row", 1, "retail", "A", "GE", "shop", "30 GEL")));
        assertThat(shopQuotes()).isEmpty();
    }

    @Test
    void changingOnlyScopeAtTheSameVersionIsRejectedWithoutRemovingOriginal() {
        var original = chunk("row", 1, "private", "A", "GE", "shop", "30 GEL");
        writer().upsert(original);
        assertThatIllegalArgumentException().isThrownBy(() -> writer().upsert(
                chunk("row", 1, "retail", "A", "GE", "shop", "30 GEL")));
        assertThat(shopQuotes()).isEmpty();
        assertThat(reader().search(query(Set.of("private"), TODAY, 1))).containsExactly(original.hit());
    }

    @Test
    void movingToAPrivateSpaceAtANewerVersionRevokesOldVisibility() {
        var publicVersion = chunk("row", 1, "retail", "A", "GE", "shop", "old price");
        var restrictedVersion = chunk("row", 2, "private", "A", "GE", "shop", "new price");
        writer().upsert(publicVersion);
        writer().upsert(restrictedVersion);
        writer().upsert(publicVersion);
        assertThat(shopQuotes()).isEmpty();
        assertThat(reader().search(query(Set.of("private"), TODAY, 1))).containsExactly(restrictedVersion.hit());
    }

    @Test
    void aNewerWithdrawalSuppressesTheLiveVersionAndItsReplay() {
        var original = chunk("row", 1, "retail", "A", "GE", "shop", "30 GEL");
        writer().upsert(original);
        writer().withdraw("row", 3);
        writer().withdraw("row", 2);
        writer().upsert(chunk("row", 3, "retail", "A", "GE", "shop", "replay"));
        writer().upsert(original);
        assertThat(shopQuotes()).isEmpty();
    }

    @Test
    void limitSelectsDistinctEligibleHitsWithoutPrescribingBackendRanking() {
        var first = tariff("shop-1", "shop", TODAY, TOMORROW, "10 GEL");
        var second = tariff("shop-2", "shop", TODAY, TOMORROW, "20 GEL");
        var third = tariff("shop-3", "shop", TODAY, TOMORROW, "30 GEL");
        writer().upsert(first);
        writer().upsert(second);
        writer().upsert(third);
        writer().upsert(tariff("online", "web", TODAY, TOMORROW, "5 GEL"));

        var eligible = Set.of(first.hit(), second.hit(), third.hit());
        var hits = reader().search(query(RETAIL, TODAY, 2));
        assertThat(hits).hasSize(2).doesNotHaveDuplicates().allMatch(eligible::contains);
    }

    @Test
    void validityFilteringPrecedesTheCandidateLimit() {
        // "a-expired" sorts before "z-current", so truncating before the validity filter would
        // return the expired candidate.
        writer().upsert(tariff("a-expired", "shop", YESTERDAY, TODAY, "20 GEL"));
        var current = tariff("z-current", "shop", TODAY, TOMORROW, "30 GEL");
        writer().upsert(current);

        assertThat(reader().search(query(RETAIL, TODAY, 1))).containsExactly(current.hit());
    }

    @Test
    void changingOnlyBodyAtTheSameVersionIsRejectedAndPreservesOriginal() {
        var original = tariff("row", "shop", TODAY, TOMORROW, "10 GEL");
        writer().upsert(original);
        assertThatIllegalArgumentException().isThrownBy(() -> writer().upsert(
                tariff("row", "shop", TODAY, TOMORROW, "30 GEL")));
        assertThat(shopQuotes()).containsExactly(original.hit());
    }

    @Test
    void experienceLevelMetadataSurvivesTheRoundTrip() {
        var hit = new EvidenceHit("experience", 1, "catalog/A#experience", "30 GEL",
                dims("A", "GE", "shop"), YESTERDAY, TOMORROW, TrustLevel.EXPERIENCE);
        writer().upsert(new IndexedChunk(hit, "retail"));
        assertThat(shopQuotes()).containsExactly(hit);
    }

    @Test
    void genericDimensionsFilterExactlyAndSupportLimitVersionAndWithdraw() {
        Set<String> travel = Set.of("travel");
        var goldMeal = new IndexedChunk(new EvidenceHit("gold-meal", 1, "expense#gold-meal",
                "50 GEL", Map.of("city", "Tbilisi", "employeeLevel", "gold",
                        "expenseType", "meal"), YESTERDAY, null, TrustLevel.OFFICIAL), "travel");
        var goldHotel = new IndexedChunk(new EvidenceHit("gold-hotel", 1, "expense#gold-hotel",
                "80 GEL", Map.of("city", "Tbilisi", "employeeLevel", "gold",
                        "expenseType", "hotel"), YESTERDAY, null, TrustLevel.OFFICIAL), "travel");
        writer().upsert(goldMeal);
        writer().upsert(goldHotel);
        writer().upsert(new IndexedChunk(new EvidenceHit("silver-meal", 1, "expense#silver-meal",
                "30 GEL", Map.of("city", "Tbilisi", "employeeLevel", "silver",
                        "expenseType", "meal"), YESTERDAY, null, TrustLevel.OFFICIAL), "travel"));
        writer().upsert(new IndexedChunk(new EvidenceHit("batumi-meal", 1, "expense#batumi-meal",
                "40 GEL", Map.of("city", "Batumi", "employeeLevel", "gold",
                        "expenseType", "meal"), YESTERDAY, null, TrustLevel.OFFICIAL), "travel"));

        var query = new EvidenceQuery(new EvidenceQuery.Request("餐费", Map.of(
                "city", "Tbilisi", "employeeLevel", "gold"), TODAY, 5), travel);
        assertThat(reader().search(query)).containsExactlyInAnyOrder(goldMeal.hit(), goldHotel.hit());

        var limited = new EvidenceQuery(new EvidenceQuery.Request("餐费", Map.of(
                "city", "Tbilisi", "employeeLevel", "gold"), TODAY, 1), travel);
        assertThat(reader().search(limited)).hasSize(1)
                .allMatch(hit -> hit.dimensions().get("city").equals("Tbilisi"));

        // Empty query dimensions mean no dimension filter: only grant, withdrawal and validity
        // constrain the result.
        var allTravel = new EvidenceQuery(new EvidenceQuery.Request("餐费", Map.of(), TODAY, 10),
                travel);
        assertThat(reader().search(allTravel)).hasSize(4);

        writer().withdraw("gold-meal", 1);
        assertThat(reader().search(query)).containsExactly(goldHotel.hit());

        var upgraded = new IndexedChunk(new EvidenceHit("gold-meal", 2, "expense#gold-meal",
                "55 GEL", goldMeal.hit().dimensions(), YESTERDAY, null, TrustLevel.OFFICIAL),
                "travel");
        writer().upsert(upgraded);
        assertThat(reader().search(query)).containsExactlyInAnyOrder(upgraded.hit(),
                goldHotel.hit());
    }

    @Test
    void changingOnlyTrustAtTheSameVersionIsRejected() {
        assertSameVersionChangeRejected(new IndexedChunk(
                rowHit("A", "GE", "shop", TODAY, TOMORROW, TrustLevel.EXPERIENCE), "retail"));
    }

    @Test
    void changingOnlyValidityAtTheSameVersionIsRejected() {
        assertSameVersionChangeRejected(new IndexedChunk(
                rowHit("A", "GE", "shop", YESTERDAY, TOMORROW, TrustLevel.OFFICIAL), "retail"));
    }

    @Test
    void changingOnlyProductAtTheSameVersionIsRejected() {
        assertSameVersionChangeRejected(new IndexedChunk(
                rowHit("B", "GE", "shop", TODAY, TOMORROW, TrustLevel.OFFICIAL), "retail"));
    }

    @Test
    void changingOnlyRegionAtTheSameVersionIsRejected() {
        assertSameVersionChangeRejected(new IndexedChunk(
                rowHit("A", "US", "shop", TODAY, TOMORROW, TrustLevel.OFFICIAL), "retail"));
    }

    @Test
    void changingOnlyChannelAtTheSameVersionIsRejected() {
        assertSameVersionChangeRejected(new IndexedChunk(
                rowHit("A", "GE", "web", TODAY, TOMORROW, TrustLevel.OFFICIAL), "retail"));
    }

    private void assertSameVersionChangeRejected(IndexedChunk changed) {
        var original = tariff("row", "shop", TODAY, TOMORROW, "10 GEL");
        writer().upsert(original);
        assertThatIllegalArgumentException().isThrownBy(() -> writer().upsert(changed));
        assertThat(shopQuotes()).containsExactly(original.hit());
    }

    private static EvidenceHit rowHit(String product, String region, String channel, Instant from,
                                      Instant until, TrustLevel trust) {
        return new EvidenceHit("row", 1, "catalog/A#row", "10 GEL",
                dims(product, region, channel), from, until, trust);
    }

    private List<EvidenceHit> shopQuotes() {
        return reader().search(query(RETAIL, TODAY, 5));
    }

    static EvidenceQuery query(Set<String> grants, Instant at, int limit) {
        return new EvidenceQuery(new EvidenceQuery.Request("A 套餐在营业厅办理多少钱？",
                dims("A", "GE", "shop"), at, limit), grants);
    }

    static IndexedChunk chunk(String id, long version, String space, String product, String region,
                              String channel, String text) {
        return new IndexedChunk(new EvidenceHit(id, version, "catalog/" + product + "#" + id, text,
                dims(product, region, channel), YESTERDAY, null, TrustLevel.OFFICIAL), space);
    }

    private static IndexedChunk tariff(String id, String channel, Instant from, Instant until, String price) {
        return new IndexedChunk(new EvidenceHit(id, 1, "catalog/A#" + id, price,
                dims("A", "GE", channel), from, until, TrustLevel.OFFICIAL), "retail");
    }

    static Map<String, String> dims(String product, String region, String channel) {
        return Map.of("product", product, "region", region, "channel", channel);
    }
}
