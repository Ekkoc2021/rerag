package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IngestServicePublishRowsTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-02-01T00:00:00Z");

    private final InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
    private final InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final IngestService service = new IngestService(
            (documentId, filename, content) -> List.of(), index, store, epoch);

    @Test
    void publishRowsRecordsSnapshotBumpsEpochAndWithdrawsMissingChunks() {
        PublishResult first = service.publishRows(metadata(1),
                List.of(chunk("A", 1, "30 GEL"), chunk("B", 1, "40 GEL")));

        assertThat(first.changed()).isTrue();
        assertThat(first.chunkIds()).containsExactlyInAnyOrder("tariff:A", "tariff:B");
        assertThat(epoch.current()).isEqualTo(1);
        assertThat(search()).extracting(EvidenceHit::chunkId)
                .containsExactly("tariff:A", "tariff:B");

        PublishResult second = service.publishRows(metadata(2),
                List.of(chunk("A", 2, "30 GEL")));

        assertThat(second.changed()).isTrue();
        assertThat(epoch.current()).isEqualTo(2);
        assertThat(search()).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo("tariff:A");
            assertThat(hit.documentVersion()).isEqualTo(2);
        });
        assertThat(store.chunkIds("tariff", 2)).contains(Set.of("tariff:A"));

        PublishResult replay = service.publishRows(metadata(2),
                List.of(chunk("A", 2, "30 GEL")));

        assertThat(replay.changed()).isFalse();
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void publishRowsRejectsInvalidInputWithoutWritingAnything() {
        assertThatThrownBy(() -> service.publishRows(null, List.of(chunk("A", 1, "30 GEL"))))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.publishRows(
                new DocumentMetadata("tar\0iff", 1, "retail", TrustLevel.OFFICIAL,
                        Map.of(), null, null),
                List.of(chunk("A", 1, "30 GEL"))))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1), null))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1), List.of(
                chunk("A", 1, "30 GEL"), chunk("A", 1, "40 GEL"))))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(chunk("A", 1, "30\0GEL"))))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(chunk("A\0", 1, "30 GEL"))))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(chunk("A", 2, "30 GEL"))))
                .isInstanceOf(IngestValidationException.class);
        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(new IndexedChunk(new EvidenceHit("tariff:A", 1, "row:A", "30 GEL",
                        Map.of("product", "A", "region", "GE", "channel", "shop"),
                        FROM, UNTIL, TrustLevel.OFFICIAL), "other"))))
                .isInstanceOf(IngestValidationException.class);

        assertThat(search()).isEmpty();
        assertThat(store.latestVersion("tariff")).isEmpty();
        assertThat(epoch.current()).isZero();
    }

    @Test
    void publishRowsWithEmptySnapshotWithdrawsAllPreviousChunksAndRecordsEmptySnapshot() {
        service.publishRows(metadata(1),
                List.of(chunk("A", 1, "30 GEL"), chunk("B", 1, "40 GEL")));
        assertThat(search()).hasSize(2);

        PublishResult empty = service.publishRows(metadata(2), List.of());

        assertThat(empty.changed()).isTrue();
        assertThat(empty.chunkIds()).isEmpty();
        assertThat(search()).isEmpty();
        assertThat(epoch.current()).isEqualTo(2);
        assertThat(store.latestVersion("tariff")).hasValue(2);
        assertThat(store.chunkIds("tariff", 2)).isPresent();
        assertThat(store.chunkIds("tariff", 2).orElseThrow()).isEmpty();

        PublishResult replay = service.publishRows(metadata(2), List.of());
        assertThat(replay.changed()).isFalse();
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void publishRowsMapsSameVersionChangedContentToVersionConflict() {
        service.publishRows(metadata(1), List.of(chunk("A", 1, "30 GEL")));

        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(chunk("A", 1, "40 GEL"))))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search()).singleElement()
                .extracting(EvidenceHit::text).isEqualTo("30 GEL");
    }

    @Test
    void publishRowsRejectsStaleAndWithdrawnVersions() {
        service.publishRows(metadata(2), List.of(chunk("A", 2, "30 GEL")));

        assertThatThrownBy(() -> service.publishRows(metadata(1),
                List.of(chunk("A", 1, "30 GEL"))))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);

        service.withdraw("tariff", 2);
        assertThatThrownBy(() -> service.publishRows(metadata(2),
                List.of(chunk("A", 2, "30 GEL"))))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_WITHDRAWN);
    }

    private List<EvidenceHit> search() {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "月费多少？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, 10), Set.of("retail")));
    }

    private static DocumentMetadata metadata(long version) {
        return new DocumentMetadata("tariff", version, "retail", TrustLevel.OFFICIAL,
                Map.of(), null, null);
    }

    private static IndexedChunk chunk(String key, long version, String text) {
        return new IndexedChunk(new EvidenceHit("tariff:" + key, version, "row:" + key, text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail");
    }
}
