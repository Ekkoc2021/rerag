package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Shared behavioral contract for {@link DocumentCatalog} implementations. */
public abstract class DocumentCatalogContract {

    protected static final Instant UPDATED = Instant.parse("2026-06-01T00:00:00Z");

    protected abstract DocumentCatalog catalog();

    @Test
    void recordsMetadataAndChunkCountPerVersionWithoutKeepingASecondChunkIdCopy() {
        Set<String> chunkIds = new HashSet<>(Set.of("doc:c1", "doc:c2"));
        catalog().save(metadata("doc", 1, "retail"), chunkIds, UPDATED);
        chunkIds.add("doc:changed-after-save");

        DocumentCatalogEntry entry = catalog().find("doc", 1).orElseThrow();
        assertThat(entry.metadata()).isEqualTo(metadata("doc", 1, "retail"));
        assertThat(entry.chunkCount()).isEqualTo(2);
        assertThat(entry.updatedAt()).isEqualTo(UPDATED);
    }

    @Test
    void findsTheLatestVersionAndListsOnlyTheRequestedKnowledgeSpace() {
        catalog().save(metadata("a", 1, "retail"), Set.of("a:c1"), UPDATED);
        catalog().save(metadata("a", 3, "retail"), Set.of("a:c1", "a:c2"),
                UPDATED.plusSeconds(60));
        catalog().save(metadata("b", 1, "retail"), Set.of("b:c1"), UPDATED);
        catalog().save(metadata("c", 1, "private"), Set.of("c:c1"), UPDATED);

        assertThat(catalog().latest("a")).map(entry -> entry.metadata().version()).hasValue(3L);
        assertThat(catalog().latest("missing")).isEmpty();
        assertThat(catalog().listByKnowledgeSpace("retail"))
                .extracting(entry -> entry.metadata().documentId() + "@"
                        + entry.metadata().version())
                .containsExactly("a@1", "a@3", "b@1");
        assertThat(catalog().listByKnowledgeSpace("private"))
                .extracting(entry -> entry.metadata().documentId()).containsExactly("c");
        assertThat(catalog().listByKnowledgeSpace("unknown")).isEmpty();
    }

    @Test
    void listByKnowledgeSpaceUsesJavaStringOrderIndependentOfDatabaseCollation() {
        catalog().save(metadata("doc-a", 1, "retail"), Set.of("a:c1"), UPDATED);
        catalog().save(metadata("doc-Z", 1, "retail"), Set.of("z:c1"), UPDATED);
        catalog().save(metadata("doc-B", 2, "retail"), Set.of("b:c2"), UPDATED);
        catalog().save(metadata("doc-B", 1, "retail"), Set.of("b:c1"), UPDATED);
        catalog().save(metadata("文档-甲", 1, "retail"), Set.of("j:c1"), UPDATED);
        catalog().save(metadata("文档-乙", 1, "retail"), Set.of("y:c1"), UPDATED);

        assertThat(catalog().listByKnowledgeSpace("retail"))
                .extracting(entry -> entry.metadata().documentId() + "@"
                        + entry.metadata().version())
                .containsExactly("doc-B@1", "doc-B@2", "doc-Z@1", "doc-a@1",
                        "文档-乙@1", "文档-甲@1");
    }

    @Test
    void listsEveryVersionOfOneDocumentForWholeDocumentDeletion() {
        catalog().save(metadata("a", 1, "retail"), Set.of("a:c1"), UPDATED);
        catalog().save(metadata("a", 3, "retail"), Set.of("a:c1", "a:c2"),
                UPDATED.plusSeconds(60));
        catalog().save(metadata("b", 1, "retail"), Set.of("b:c1"), UPDATED);

        assertThat(catalog().listByDocument("a"))
                .extracting(entry -> entry.metadata().version()).containsExactly(1L, 3L);
        assertThat(catalog().listByDocument("missing")).isEmpty();
    }

    @Test
    void removingOneVersionKeepsOtherVersionsAndIsIdempotent() {
        catalog().save(metadata("doc", 1, "retail"), Set.of("doc:c1"), UPDATED);
        catalog().save(metadata("doc", 2, "retail"), Set.of("doc:c1"), UPDATED);

        catalog().remove("doc", 2);
        catalog().remove("doc", 2);

        assertThat(catalog().find("doc", 2)).isEmpty();
        assertThat(catalog().latest("doc")).map(entry -> entry.metadata().version()).hasValue(1L);
        catalog().remove("doc", 1);
        assertThat(catalog().latest("doc")).isEmpty();
    }

    @Test
    void savingTheSameVersionReplacesEveryMetadataFieldAndTheChunkCount() {
        catalog().save(metadata("doc", 1, "retail"), Set.of("c1"), UPDATED);
        DocumentMetadata replacement = new DocumentMetadata("doc", 1, "other",
                TrustLevel.EXPERIENCE, Map.of("region", "GB", "channel", "web"),
                UPDATED, UPDATED.plusSeconds(3600));
        Instant later = UPDATED.plusSeconds(60);

        catalog().save(replacement, Set.of("c1", "c2", "c3"), later);

        DocumentCatalogEntry entry = catalog().find("doc", 1).orElseThrow();
        assertThat(entry.metadata()).isEqualTo(replacement);
        assertThat(entry.chunkCount()).isEqualTo(3);
        assertThat(entry.updatedAt()).isEqualTo(later);
        assertThat(catalog().listByKnowledgeSpace("retail")).isEmpty();
        assertThat(catalog().listByKnowledgeSpace("other")).hasSize(1);
    }

    @Test
    void roundTripsGenericDimensionsIncludingChineseValues() {
        DocumentMetadata metadata = new DocumentMetadata("travel-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of("city", "第比利斯", "employeeLevel", "gold",
                        "expenseType", "餐费"), UPDATED, null);

        catalog().save(metadata, Set.of("c1"), UPDATED);

        assertThat(catalog().find("travel-doc", 1))
                .contains(new DocumentCatalogEntry(metadata, 1, UPDATED));
    }

    @Test
    void rejectsMalformedSavesAndReads() {
        assertThatThrownBy(() -> catalog().save(metadata("doc", 1, "retail"), Set.of(), UPDATED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog().save(metadata("doc", 1, "retail"), Set.of(" "),
                UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog().save(metadata("doc", 1, "retail"), null, UPDATED))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> catalog().save(metadata("doc", 1, "retail"), Set.of("doc:c1"),
                null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> catalog().find(" ", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog().find("doc", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog().listByKnowledgeSpace(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog().remove("doc", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    protected static DocumentMetadata metadata(String documentId, long version,
                                                String knowledgeSpace) {
        return new DocumentMetadata(documentId, version, knowledgeSpace, TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null);
    }
}
