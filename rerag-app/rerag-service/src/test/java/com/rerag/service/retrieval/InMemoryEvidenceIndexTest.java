package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class InMemoryEvidenceIndexTest extends EvidenceBackendContract {
    private final InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();

    @Override protected EvidenceRetriever reader() { return index; }
    @Override protected ChunkIndexWriter writer() { return index; }

    @Test
    void exactLookupUsesStableChunkIdOrderNotInsertionOrderOrPrice() {
        for (String id : new String[]{"z", "a", "m"}) {
            index.upsert(chunk(id, 1, "retail", "A", "GE", "shop", priceOutOfIdOrder(id)));
        }
        assertThat(index.search(query(RETAIL, TODAY, 2))).extracting(EvidenceHit::chunkId).containsExactly("a", "m");
    }

    // Both price orders differ from the expected chunk ID order a, m, z:
    // ascending is z, a, m and descending is m, a, z.
    private static String priceOutOfIdOrder(String id) {
        return switch (id) {
            case "z" -> "1 GEL";
            case "a" -> "2 GEL";
            default -> "3 GEL";
        };
    }

    @Test
    void absentProductDimensionIsSimplyNotFiltered() {
        // Generic semantics: the query filters only the dimensions it actually carries.
        var request = new EvidenceQuery.Request("A in shop",
                Map.of("region", "GE", "channel", "shop"), TODAY, 5);
        var withoutProduct = new IndexedChunk(new EvidenceHit("no-product", 1, "catalog#no-product",
                "10 GEL", Map.of("region", "GE", "channel", "shop"), YESTERDAY, null,
                TrustLevel.OFFICIAL), "retail");
        var withProduct = chunk("with-product", 1, "retail", "A", "GE", "shop", "20 GEL");
        index.upsert(withoutProduct);
        index.upsert(withProduct);
        assertThat(index.search(new EvidenceQuery(request, RETAIL)))
                .containsExactly(withoutProduct.hit(), withProduct.hit());
    }

    @Test
    void queryScopeAndReturnedHitsAreReadOnlySnapshots() {
        var grants = new HashSet<>(RETAIL);
        var query = query(grants, TODAY, 5);
        grants.clear();
        assertThatThrownBy(() -> query.grantedSpaces().add("private"))
                .isInstanceOf(UnsupportedOperationException.class);
        var row = chunk("row", 1, "retail", "A", "GE", "shop", "30 GEL");
        index.upsert(row);
        var result = index.search(query);
        index.withdraw("row", 1);
        assertThat(result).containsExactly(row.hit());
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void malformedRequestsAndGrantsCannotBroadenTheSearch() {
        var request = new EvidenceQuery.Request("quote?", EvidenceBackendContract.dims("A", "GE", "shop"), TODAY, 1);
        assertThatThrownBy(() -> new EvidenceQuery(request, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EvidenceQuery(request, Set.of(" "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceQuery.Request("quote?", Map.of("product", " ", "region", "GE", "channel", "shop"), TODAY, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceQuery.Request("quote?", Map.of("product", "A", "region", "", "channel", "shop"), TODAY, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> query(RETAIL, TODAY, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> query(RETAIL, null, 1)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void malformedEvidenceAndWithdrawalAreRejected() {
        var hit = new EvidenceHit("row", 1, "catalog/A#row", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), TODAY, TOMORROW, TrustLevel.OFFICIAL);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "catalog/A#row", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), TODAY, TODAY, TrustLevel.OFFICIAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "catalog/A#row", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), TODAY, YESTERDAY, TrustLevel.OFFICIAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", -1, "source", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), null, null, TrustLevel.OFFICIAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "  ", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), null, null, TrustLevel.OFFICIAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "source", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), null, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "source", "30 GEL",
                null, null, null, TrustLevel.OFFICIAL))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EvidenceHit("row", 1, "source", "30 GEL",
                Map.of("product", " ", "region", "GE", "channel", "shop"), null, null, TrustLevel.OFFICIAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexedChunk(hit, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> index.withdraw("row", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> index.withdraw("", 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void returnedHitsCarryTheirApplicabilityMetadata() {
        var hit = new EvidenceHit("row", 1, "catalog/A#row", "30 GEL",
                EvidenceBackendContract.dims("A", "GE", "shop"), YESTERDAY, TOMORROW, TrustLevel.EXPERIENCE);
        index.upsert(new IndexedChunk(hit, "retail"));
        assertThat(index.search(query(RETAIL, TODAY, 1))).containsExactly(hit);
    }

    @Test
    void authorizationSnapshotCannotBeWidenedByMutatingTheOriginalSet() {
        var grants = new HashSet<>(Set.of("retail"));
        var query = query(grants, TODAY, 1);
        grants.add("private");
        index.upsert(chunk("sealed", 1, "private", "A", "GE", "shop", "private price"));
        assertThat(index.search(query)).isEmpty();
    }
}
