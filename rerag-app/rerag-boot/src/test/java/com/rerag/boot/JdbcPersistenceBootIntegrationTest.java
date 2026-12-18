package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.persistence.JdbcDocumentCatalog;
import com.rerag.service.persistence.JdbcDocumentVersionStore;
import com.rerag.service.persistence.JdbcTraceStore;
import com.rerag.service.retrieval.TrustLevel;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.retrieval.mode=memory",
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "spring.datasource.url=jdbc:h2:mem:rerag_boot_jdbc"
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class JdbcPersistenceBootIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    @MockitoBean
    private ChatModel chatModel;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DocumentVersionStore versionStore;

    @Autowired
    private DocumentCatalog catalog;

    @Autowired
    private TraceStore traceStore;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM document_version_chunk");
        jdbcTemplate.update("DELETE FROM document_version");
        jdbcTemplate.update("DELETE FROM document_catalog");
        jdbcTemplate.update("DELETE FROM answer_trace");
    }

    @Test
    void wiresJdbcStoresAsCglibProxiesAndCreatesTheSchema() {
        assertThat(dataSource).isInstanceOf(HikariDataSource.class);
        assertThat(jdbcTemplate.getDataSource()).isSameAs(dataSource);
        assertCglibProxy(versionStore, JdbcDocumentVersionStore.class);
        assertCglibProxy(catalog, JdbcDocumentCatalog.class);
        assertCglibProxy(traceStore, JdbcTraceStore.class);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM document_version",
                Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM document_version_chunk",
                Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM document_catalog",
                Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answer_trace",
                Long.class)).isZero();
    }

    @Test
    void versionStoreRecordRollsBackOnDatabaseFailure() {
        versionStore.record("rollback-doc", 1, Set.of("c1", "c2"));
        jdbcTemplate.execute("ALTER TABLE document_version_chunk ADD CONSTRAINT"
                + " chk_boot_version_fail CHECK (chunk_id <> 'FAIL')");
        try {
            assertThatThrownBy(() -> versionStore.record("rollback-doc", 1,
                    Set.of("c1", "FAIL")))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE document_version_chunk"
                    + " DROP CONSTRAINT chk_boot_version_fail");
        }

        assertThat(versionStore.chunkIds("rollback-doc", 1)).contains(Set.of("c1", "c2"));
        assertThat(versionStore.latestVersion("rollback-doc")).hasValue(1);
    }

    @Test
    void catalogSaveRollsBackOnDatabaseFailure() {
        DocumentMetadata original = new DocumentMetadata("rollback-catalog", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null);
        catalog.save(original, Set.of("c1"), NOW);
        DocumentMetadata failing = new DocumentMetadata("rollback-catalog", 1, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "FAIL"), null, null);
        jdbcTemplate.execute("ALTER TABLE document_catalog ADD CONSTRAINT"
                + " chk_boot_catalog_fail CHECK (dimensions NOT LIKE '%FAIL%')");
        try {
            assertThatThrownBy(() -> catalog.save(failing, Set.of("c1", "c2"),
                    NOW.plusSeconds(1)))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE document_catalog"
                    + " DROP CONSTRAINT chk_boot_catalog_fail");
        }

        assertThat(catalog.find("rollback-catalog", 1).orElseThrow().metadata())
                .isEqualTo(original);
    }

    @Test
    void traceStoreSaveRollsBackOnDatabaseFailure() {
        AnswerTrace original = new AnswerTrace("rollback-trace", "alice", List.of("retail"),
                "问题？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW);
        traceStore.save(original);
        AnswerTrace failing = new AnswerTrace("rollback-trace", "alice", List.of("retail"),
                "问题？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                NOW, "FAIL", null, false, 1, false, 1, 1L, NOW.plusSeconds(1));
        jdbcTemplate.execute("ALTER TABLE answer_trace ADD CONSTRAINT"
                + " chk_boot_trace_fail CHECK (outcome <> 'FAIL')");
        try {
            assertThatThrownBy(() -> traceStore.save(failing))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE answer_trace"
                    + " DROP CONSTRAINT chk_boot_trace_fail");
        }

        assertThat(traceStore.find("rollback-trace")).contains(original);
    }

    private static void assertCglibProxy(Object bean, Class<?> targetClass) {
        assertThat(AopUtils.isAopProxy(bean)).isTrue();
        assertThat(AopUtils.isCglibProxy(bean)).isTrue();
        assertThat(AopUtils.getTargetClass(bean)).isEqualTo(targetClass);
    }
}
