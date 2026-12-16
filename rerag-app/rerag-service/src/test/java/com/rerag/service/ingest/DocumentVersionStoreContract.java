package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Shared behavioral contract for {@link DocumentVersionStore} implementations. */
public abstract class DocumentVersionStoreContract {

    protected abstract DocumentVersionStore store();

    @Test
    void recordsImmutableSnapshotsAndFindsTheLatestVersionBeforeAnother() {
        Set<String> v1 = new HashSet<>(Set.of("c1", "c2"));
        store().record("doc", 1, v1);
        v1.add("changed-after-record");
        store().record("doc", 3, Set.of("c3"));

        assertThat(store().chunkIds("doc", 1)).contains(Set.of("c1", "c2"));
        assertThat(store().chunkIdsBefore("doc", 2)).contains(Set.of("c1", "c2"));
        assertThat(store().chunkIdsBefore("doc", 3)).contains(Set.of("c1", "c2"));
        assertThat(store().chunkIdsBefore("doc", 4)).contains(Set.of("c3"));
        assertThat(store().chunkIds("doc", 2)).isEmpty();
        assertThat(store().chunkIdsBefore("doc", 1)).isEmpty();
        assertThat(store().latestVersion("doc")).hasValue(3);
        assertThat(store().latestVersion("other")).isEmpty();
    }

    @Test
    void snapshotsCannotBeMutatedThroughReturnedSets() {
        store().record("doc", 1, Set.of("c1"));
        Set<String> snapshot = store().chunkIds("doc", 1).orElseThrow();
        assertThatThrownBy(() -> snapshot.add("c2"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void tracksWithdrawnVersionsWithoutDiscardingTheirSnapshots() {
        store().record("doc", 1, Set.of("c1"));
        store().record("doc", 2, Set.of("c1", "c2"));

        store().markWithdrawn("doc", 1);

        assertThat(store().isWithdrawn("doc", 1)).isTrue();
        assertThat(store().isWithdrawn("doc", 2)).isFalse();
        assertThat(store().isWithdrawn("doc", 3)).isFalse();
        assertThat(store().chunkIds("doc", 1)).contains(Set.of("c1"));
        assertThat(store().latestVersion("doc")).hasValue(2);
        assertThat(store().chunkIdsBefore("doc", 3))
                .contains(Set.of("c1", "c2"));

        store().markWithdrawn("doc", 2);
        assertThat(store().isWithdrawn("doc", 2)).isTrue();
        assertThat(store().latestVersion("doc")).hasValue(2);
    }

    @Test
    void markingAnUnrecordedVersionWithdrawnDoesNotInventASnapshot() {
        store().markWithdrawn("doc", 2);

        assertThat(store().isWithdrawn("doc", 2)).isTrue();
        assertThat(store().chunkIds("doc", 2)).isEmpty();
        assertThat(store().latestVersion("doc")).isEmpty();
        assertThat(store().chunkIdsBefore("doc", 3)).isEmpty();
    }

    @Test
    void recordReplacesTheSnapshotAndACloselyRepeatedReplayIsIdempotent() {
        store().record("doc", 1, Set.of("c1", "c2"));
        store().record("doc", 1, Set.of("c1", "c2"));

        assertThat(store().chunkIds("doc", 1)).contains(Set.of("c1", "c2"));
        assertThat(store().latestVersion("doc")).hasValue(1);

        store().record("doc", 1, Set.of("c3"));

        assertThat(store().chunkIds("doc", 1)).contains(Set.of("c3"));
        assertThat(store().chunkIdsBefore("doc", 2)).contains(Set.of("c3"));
    }

    @Test
    void recordsAnEmptySnapshotDistinctFromAnUnrecordedVersion() {
        store().record("doc", 1, Set.of());

        assertThat(store().chunkIds("doc", 1)).contains(Set.of());
        assertThat(store().latestVersion("doc")).hasValue(1);
        assertThat(store().chunkIds("doc", 2)).isEmpty();
    }

    @Test
    void rejectsMalformedRecords() {
        assertThatThrownBy(() -> store().record(" ", 1, Set.of("c1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().record("doc", 0, Set.of("c1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().record("doc", 1, Set.of(" ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().record("doc", 1, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> store().markWithdrawn("doc", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().isWithdrawn(" ", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
