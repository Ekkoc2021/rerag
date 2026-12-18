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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@Tag("postgres")
@EnabledIfEnvironmentVariable(named = "RERAG_PG_URL", matches = "(?s).*\\S.*")
@SpringJUnitConfig(PostgresPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.persistence.trace-max-rows=2"
})
class JdbcDocumentCatalogPostgresTest extends DocumentCatalogContract {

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
    void concurrentFirstSaveSucceeds() throws Exception {
        for (int i = 0; i < 4; i++) {
            String documentId = "pg-first-catalog-" + i;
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
        String longValue = "x".repeat(5000);
        DocumentMetadata metadata = new DocumentMetadata(longValue, 1, longValue,
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null);
        catalog.save(metadata, Set.of("c".repeat(8000)), UPDATED);

        assertThat(catalog.find(longValue, 1))
                .contains(new DocumentCatalogEntry(metadata, 1, UPDATED));
        assertThatThrownBy(() -> catalog.save(new DocumentMetadata("doc\0", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null),
                Set.of("c1"), UPDATED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.save(metadata("doc", 1, "retail\0"), Set.of("c1"),
                UPDATED)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void truncatesTimestampsToMicrosecondsOnRoundTrip() {
        Instant validFrom = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Instant validUntil = Instant.parse("2026-06-02T00:00:00.987654321Z");
        Instant updatedAt = Instant.parse("2026-06-03T04:05:06.111222333Z");
        DocumentMetadata metadata = new DocumentMetadata("pg-nanos-doc", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                validFrom, validUntil);

        catalog.save(metadata, Set.of("c1"), updatedAt);

        DocumentCatalogEntry entry = catalog.find("pg-nanos-doc", 1).orElseThrow();
        assertThat(entry.metadata().validFrom())
                .isEqualTo(validFrom.truncatedTo(ChronoUnit.MICROS));
        assertThat(entry.metadata().validUntil())
                .isEqualTo(validUntil.truncatedTo(ChronoUnit.MICROS));
        assertThat(entry.updatedAt()).isEqualTo(updatedAt.truncatedTo(ChronoUnit.MICROS));
    }
}
