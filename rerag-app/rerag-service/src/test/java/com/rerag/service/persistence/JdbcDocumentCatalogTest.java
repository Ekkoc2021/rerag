package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentCatalogContract;
import com.rerag.service.ingest.DocumentCatalogEntry;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(JdbcPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.persistence.trace-max-rows=2"
})
class JdbcDocumentCatalogTest extends DocumentCatalogContract {

    @Autowired
    private DocumentCatalog catalog;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    protected DocumentCatalog catalog() {
        return catalog;
    }

    @BeforeEach
    void cleanTable() {
        jdbcTemplate.update("DELETE FROM document_catalog");
    }

    @Test
    void failedReplacementLeavesThePreviousEntryUntouched() {
        catalog.save(metadata("doc", 1, "retail"), Set.of("c1"), UPDATED);
        DocumentMetadata failing = new DocumentMetadata("doc", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "FAIL"), null, null);

        jdbcTemplate.execute("ALTER TABLE document_catalog ADD CONSTRAINT"
                + " chk_catalog_replace_fail CHECK (dimensions NOT LIKE '%FAIL%')");
        try {
            assertThatThrownBy(() -> catalog.save(failing, Set.of("c1", "c2"),
                    UPDATED.plusSeconds(30)))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE document_catalog"
                    + " DROP CONSTRAINT chk_catalog_replace_fail");
        }

        assertThat(catalog.find("doc", 1)).isPresent();
        assertThat(catalog.find("doc", 1).orElseThrow().metadata())
                .isEqualTo(metadata("doc", 1, "retail"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_catalog WHERE document_id = ?", Long.class, "doc"))
                .isEqualTo(1L);
    }

    @Test
    void concurrentFirstSaveOfTheSameVersionSucceeds() throws Exception {
        for (int i = 0; i < 8; i++) {
            String documentId = "first-catalog-" + i;
            DocumentMetadata metadata = metadata(documentId, 1, "retail");
            ConcurrencyTestSupport.runConcurrently(2,
                    () -> catalog.save(metadata, Set.of("c1"), UPDATED));

            assertThat(catalog.find(documentId, 1)).isPresent();
            assertThat(catalog.find(documentId, 1).orElseThrow().metadata())
                    .isEqualTo(metadata);
        }
    }

    @Test
    void acceptsLongTextValuesAndRejectsNulCharacters() {
        String longDocumentId = "d".repeat(5000);
        String longSpace = "s".repeat(5000);
        String longProduct = "p".repeat(256);
        String longRegion = "r".repeat(256);
        String longChannel = "c".repeat(256);
        DocumentMetadata metadata = new DocumentMetadata(longDocumentId, 1, longSpace,
                TrustLevel.OFFICIAL,
                Map.of("product", longProduct, "region", longRegion, "channel", longChannel),
                null, null);
        String longChunkId = "c".repeat(10000);

        catalog.save(metadata, Set.of(longChunkId), UPDATED);

        assertThat(catalog.find(longDocumentId, 1))
                .contains(new DocumentCatalogEntry(metadata, 1, UPDATED));
        assertThat(catalog.listByKnowledgeSpace(longSpace)).hasSize(1);

        assertThatThrownBy(() -> catalog.save(metadataWithNul("doc\0", "retail", "A", "GE",
                "shop"), Set.of("c1"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadataWithNul("doc", "retail\0", "A", "GE",
                "shop"), Set.of("c1"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadataWithNul("doc", "retail", "A\0", "GE",
                "shop"), Set.of("c1"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadataWithNul("doc", "retail", "A", "GE\0",
                "shop"), Set.of("c1"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadataWithNul("doc", "retail", "A", "GE",
                "shop\0"), Set.of("c1"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadata("doc", 1, "retail"),
                Set.of("c1\0"), UPDATED)).isInstanceOf(IllegalArgumentException.class);
        assertThat(catalog.find("doc", 1)).isEmpty();
    }

    @Test
    void truncatesTimestampsToMicrosecondsOnRoundTrip() {
        Instant validFrom = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Instant validUntil = Instant.parse("2026-06-02T00:00:00.987654321Z");
        Instant updatedAt = Instant.parse("2026-06-03T04:05:06.111222333Z");
        DocumentMetadata metadata = new DocumentMetadata("nanos-doc", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                validFrom, validUntil);

        catalog.save(metadata, Set.of("c1"), updatedAt);

        DocumentCatalogEntry entry = catalog.find("nanos-doc", 1).orElseThrow();
        assertThat(entry.metadata().validFrom())
                .isEqualTo(validFrom.truncatedTo(ChronoUnit.MICROS));
        assertThat(entry.metadata().validUntil())
                .isEqualTo(validUntil.truncatedTo(ChronoUnit.MICROS));
        assertThat(entry.updatedAt()).isEqualTo(updatedAt.truncatedTo(ChronoUnit.MICROS));
    }

    private static DocumentMetadata metadataWithNul(String documentId, String space,
                                                    String productCode, String region,
                                                    String channel) {
        return new DocumentMetadata(documentId, 1, space, TrustLevel.OFFICIAL,
                Map.of("product", productCode, "region", region, "channel", channel),
                null, null);
    }
}
