package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.DocumentVersionStoreContract;
import com.rerag.service.persistence.mapper.DocumentVersionChunkMapper;
import com.rerag.service.persistence.mapper.DocumentVersionMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
class JdbcDocumentVersionStorePostgresTest extends DocumentVersionStoreContract {

    @Autowired
    private DocumentVersionStore versionStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DocumentVersionMapper versionMapper;

    @Autowired
    private DocumentVersionChunkMapper chunkMapper;

    @Override
    protected DocumentVersionStore store() {
        return versionStore;
    }

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM document_version_chunk");
        jdbcTemplate.update("DELETE FROM document_version");
    }

    @Test
    void concurrentFirstInsertAndMarkWithdrawnSucceed() throws Exception {
        for (int i = 0; i < 4; i++) {
            String documentId = "pg-first-doc-" + i;
            ConcurrencyTestSupport.runConcurrently(2,
                    () -> versionStore.record(documentId, 1, Set.of("c1", "c2")));

            assertThat(versionStore.chunkIds(documentId, 1)).contains(Set.of("c1", "c2"));
            assertThat(versionStore.latestVersion(documentId)).hasValue(1);
        }
        String withdrawnId = "pg-first-withdrawn";
        ConcurrencyTestSupport.runConcurrently(2,
                () -> versionStore.markWithdrawn(withdrawnId, 1));

        assertThat(versionStore.isWithdrawn(withdrawnId, 1)).isTrue();
        assertThat(versionStore.chunkIds(withdrawnId, 1)).isEmpty();
    }

    @Test
    void acceptsLongTextValuesAndRejectsNulCharacters() {
        String longDocumentId = "d".repeat(5000);
        String longChunkId = longDocumentId + ":" + "c".repeat(8000);

        versionStore.record(longDocumentId, 1, Set.of(longChunkId));

        assertThat(versionStore.chunkIds(longDocumentId, 1)).contains(Set.of(longChunkId));
        assertThatThrownBy(() -> versionStore.record("doc\0", 1, Set.of("c1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.record("doc", 1, Set.of("c1\0")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void truncatesRecordedAtToMicroseconds() {
        Instant instant = Instant.parse("2026-06-01T00:00:00.123456789Z");
        JdbcDocumentVersionStore store = new JdbcDocumentVersionStore(versionMapper, chunkMapper,
                Clock.fixed(instant, ZoneOffset.UTC));

        store.record("pg-nanos-doc", 1, Set.of("c1"));

        OffsetDateTime recordedAt = jdbcTemplate.queryForObject(
                "SELECT recorded_at FROM document_version"
                        + " WHERE document_id = ? AND version = ?",
                OffsetDateTime.class, "pg-nanos-doc", 1L);
        assertThat(recordedAt).isNotNull();
        assertThat(recordedAt.toInstant())
                .isEqualTo(Instant.parse("2026-06-01T00:00:00.123456Z"));
    }
}
