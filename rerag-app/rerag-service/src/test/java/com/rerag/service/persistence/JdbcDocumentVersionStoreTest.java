package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.DocumentVersionStoreContract;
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
class JdbcDocumentVersionStoreTest extends DocumentVersionStoreContract {

    @Autowired
    private DocumentVersionStore versionStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
    void failedRecordLeavesNoPartialRowsForANewVersion() {
        addFailingChunkConstraint("chk_version_new_fail");
        try {
            assertThatThrownBy(() -> versionStore.record("doc", 1, Set.of("c1", "FAIL")))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            dropFailingChunkConstraint("chk_version_new_fail");
        }

        assertThat(versionStore.chunkIds("doc", 1)).isEmpty();
        assertThat(versionStore.latestVersion("doc")).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM document_version WHERE document_id = 'doc'"))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM document_version_chunk"
                + " WHERE document_id = 'doc'")).isZero();
    }

    @Test
    void failedReplacementRollsBackToThePreviousSnapshot() {
        versionStore.record("doc", 1, Set.of("c1", "c2"));

        addFailingChunkConstraint("chk_version_replace_fail");
        try {
            assertThatThrownBy(() -> versionStore.record("doc", 1, Set.of("c1", "FAIL")))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            dropFailingChunkConstraint("chk_version_replace_fail");
        }

        assertThat(versionStore.chunkIds("doc", 1)).contains(Set.of("c1", "c2"));
        assertThat(versionStore.latestVersion("doc")).hasValue(1);
        assertThat(jdbcTemplate.queryForList(
                "SELECT chunk_id FROM document_version_chunk WHERE document_id = ?"
                        + " AND version = ? ORDER BY chunk_id",
                String.class, "doc", 1L)).containsExactly("c1", "c2");
    }

    @Test
    void concurrentLikeReRecordOfTheSameSnapshotIsIdempotent() throws Exception {
        versionStore.record("doc", 1, Set.of("c1", "c2"));
        ConcurrencyTestSupport.runConcurrently(2,
                () -> versionStore.record("doc", 1, Set.of("c1", "c2")));

        assertThat(versionStore.chunkIds("doc", 1)).contains(Set.of("c1", "c2"));
        assertThat(versionStore.latestVersion("doc")).hasValue(1);
        assertThat(count("SELECT COUNT(*) FROM document_version_chunk"
                + " WHERE document_id = 'doc' AND version = 1")).isEqualTo(2);
    }

    @Test
    void concurrentFirstInsertOfTheSameVersionSucceeds() throws Exception {
        for (int i = 0; i < 8; i++) {
            String documentId = "first-doc-" + i;
            ConcurrencyTestSupport.runConcurrently(2,
                    () -> versionStore.record(documentId, 1, Set.of("c1", "c2")));

            assertThat(versionStore.chunkIds(documentId, 1)).contains(Set.of("c1", "c2"));
            assertThat(versionStore.latestVersion(documentId)).hasValue(1);
            assertThat(count("SELECT COUNT(*) FROM document_version_chunk"
                    + " WHERE document_id = '" + documentId + "' AND version = 1"))
                    .isEqualTo(2);
        }
    }

    @Test
    void concurrentFirstMarkWithdrawnSucceeds() throws Exception {
        for (int i = 0; i < 8; i++) {
            String documentId = "first-withdrawn-" + i;
            ConcurrencyTestSupport.runConcurrently(2,
                    () -> versionStore.markWithdrawn(documentId, 1));

            assertThat(versionStore.isWithdrawn(documentId, 1)).isTrue();
            assertThat(versionStore.chunkIds(documentId, 1)).isEmpty();
            assertThat(versionStore.latestVersion(documentId)).isEmpty();
        }
    }

    @Test
    void acceptsLongTextValuesAndRejectsNulCharacters() {
        String longDocumentId = "d".repeat(5000);
        String longChunkId = longDocumentId + ":" + "c".repeat(8000);

        versionStore.record(longDocumentId, 1, Set.of(longChunkId));

        assertThat(versionStore.chunkIds(longDocumentId, 1)).contains(Set.of(longChunkId));
        assertThat(versionStore.chunkIdsBefore(longDocumentId, 2))
                .contains(Set.of(longChunkId));
        versionStore.markWithdrawn(longDocumentId, 1);
        assertThat(versionStore.isWithdrawn(longDocumentId, 1)).isTrue();

        assertThatThrownBy(() -> versionStore.record("doc\0", 1, Set.of("c1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.record("doc", 1, Set.of("c1\0")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.chunkIds("doc\0", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.chunkIdsBefore("doc\0", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.latestVersion("doc\0"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.markWithdrawn("doc\0", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> versionStore.isWithdrawn("doc\0", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void addFailingChunkConstraint(String constraintName) {
        jdbcTemplate.execute("ALTER TABLE document_version_chunk ADD CONSTRAINT "
                + constraintName + " CHECK (chunk_id <> 'FAIL')");
    }

    private void dropFailingChunkConstraint(String constraintName) {
        jdbcTemplate.execute("ALTER TABLE document_version_chunk DROP CONSTRAINT "
                + constraintName);
    }

    private long count(String sql) {
        Long result = jdbcTemplate.queryForObject(sql, Long.class);
        return result == null ? 0 : result;
    }
}
