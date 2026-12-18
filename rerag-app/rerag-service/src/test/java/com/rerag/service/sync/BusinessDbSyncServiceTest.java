package com.rerag.service.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.IngestException;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BusinessDbSyncServiceTest {

    private static final String TEMPLATE =
            "产品：{product}；地区：{region}；渠道：{channel}；月费：{price} GEL；生效：{valid_from}";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-02-01T00:00:00Z");

    private JdbcTemplate jdbc;
    private InMemoryEvidenceIndex index;
    private InMemoryDocumentVersionStore store;
    private InMemoryKnowledgeEpoch epoch;
    private IngestService ingestService;
    private BusinessDbSyncService syncService;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:rerag_business_sync_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE tariff ("
                + "product VARCHAR(64), region VARCHAR(16), channel VARCHAR(16),"
                + " price INT, valid_from TIMESTAMP, valid_until TIMESTAMP,"
                + " trust_level VARCHAR(16), updated_at TIMESTAMP)");
        index = new InMemoryEvidenceIndex();
        store = new InMemoryDocumentVersionStore();
        epoch = new InMemoryKnowledgeEpoch();
        ParserClient unusedParser = (documentId, filename, content) -> {
            throw new AssertionError("Business DB sync must not call the parser client");
        };
        ingestService = new IngestService(unusedParser, index, store, epoch);
        syncService = new BusinessDbSyncService(List.of(config(TEMPLATE)),
                new JdbcBusinessDbSource(jdbc), ingestService);
    }

    @Test
    void fullSyncPublishesRowsWithApplicabilityAndStableChunkIds() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        insert("A", "US", "shop", 35, FROM, UNTIL);
        insert("B", "GE", "shop", 40, FROM, UNTIL);

        SyncResult result = syncService.sync("tariff", 1);

        assertThat(result).isEqualTo(new SyncResult("tariff", 1, 3, true));
        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
            assertThat(hit.documentVersion()).isEqualTo(1);
            assertThat(hit.text()).startsWith("产品：A；地区：GE；渠道：shop；月费：30 GEL；生效：");
            assertThat(hit.dimensions()).containsEntry("product", "A")
                    .containsEntry("region", "GE").containsEntry("channel", "shop");
            assertThat(hit.validFrom()).isEqualTo(FROM);
            assertThat(hit.validUntil()).isEqualTo(UNTIL);
            assertThat(hit.trust()).isEqualTo(TrustLevel.OFFICIAL);
        });
        assertThat(search("A", "US", "shop")).extracting(EvidenceHit::chunkId)
                .containsExactly(dbChunkId("tariff", "A", "US", "shop"));
        assertThat(store.chunkIds("tariff", 1)).contains(Set.of(
                dbChunkId("tariff", "A", "GE", "shop"),
                dbChunkId("tariff", "A", "US", "shop"),
                dbChunkId("tariff", "B", "GE", "shop")));
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void compositeKeyProducesDistinctDeterministicChunkIds() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        insert("A", "GE", "web", 31, FROM, UNTIL);

        syncService.sync("tariff", 1);

        assertThat(search("A", "GE", "shop")).extracting(EvidenceHit::chunkId)
                .containsExactly(dbChunkId("tariff", "A", "GE", "shop"));
        assertThat(search("A", "GE", "web")).extracting(EvidenceHit::chunkId)
                .containsExactly(dbChunkId("tariff", "A", "GE", "web"));
    }

    @Test
    void rowUpdateProducesNewTextWithSameChunkIdAtHigherVersion() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 1);

        jdbc.update("UPDATE tariff SET price = ? WHERE product = ?", 45, "A");
        SyncResult result = syncService.sync("tariff", 2);

        assertThat(result.changed()).isTrue();
        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
            assertThat(hit.documentVersion()).isEqualTo(2);
            assertThat(hit.text()).contains("月费：45 GEL");
        });
        assertThat(store.chunkIds("tariff", 2))
                .contains(Set.of(dbChunkId("tariff", "A", "GE", "shop")));
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void deletedRowIsWithdrawnWhileUnchangedRowRemainsOnNextVersion() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        insert("B", "GE", "shop", 40, FROM, UNTIL);
        syncService.sync("tariff", 1);
        assertThat(search("A", "GE", "shop")).hasSize(1);
        assertThat(search("B", "GE", "shop")).hasSize(1);

        jdbc.update("DELETE FROM tariff WHERE product = ?", "B");
        SyncResult result = syncService.sync("tariff", 2);

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(search("B", "GE", "shop")).isEmpty();
        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
            assertThat(hit.documentVersion()).isEqualTo(2);
        });
        assertThat(store.chunkIds("tariff", 2))
                .contains(Set.of(dbChunkId("tariff", "A", "GE", "shop")));
    }

    @Test
    void primaryKeysContainingDelimitersDoNotCollide() {
        insert("A|B", "C", "shop", 30, FROM, UNTIL);
        insert("A", "B|C", "shop", 31, FROM, UNTIL);

        syncService.sync("tariff", 1);

        assertThat(store.chunkIds("tariff", 1).orElseThrow()).hasSize(2);
        assertThat(store.chunkIds("tariff", 1).orElseThrow()).containsExactlyInAnyOrder(
                dbChunkId("tariff", "A|B", "C", "shop"),
                dbChunkId("tariff", "A", "B|C", "shop"));
    }

    @Test
    void clearingSourceTablePublishesEmptySnapshotAndWithdrawsPreviousRows() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 1);
        assertThat(search("A", "GE", "shop")).hasSize(1);

        jdbc.update("DELETE FROM tariff");
        SyncResult result = syncService.sync("tariff", 2);

        assertThat(result).isEqualTo(new SyncResult("tariff", 2, 0, true));
        assertThat(search("A", "GE", "shop")).isEmpty();
        assertThat(store.latestVersion("tariff")).hasValue(2);
        assertThat(store.chunkIds("tariff", 2)).isPresent();
        assertThat(store.chunkIds("tariff", 2).orElseThrow()).isEmpty();
        assertThat(epoch.current()).isEqualTo(2);

        SyncResult replay = syncService.sync("tariff", 2);
        assertThat(replay.changed()).isFalse();
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void sameVersionReplayIsIdempotentAndDoesNotBumpEpoch() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        SyncResult first = syncService.sync("tariff", 1);
        long epochAfterFirst = epoch.current();

        SyncResult replay = syncService.sync("tariff", 1);

        assertThat(first.changed()).isTrue();
        assertThat(replay).isEqualTo(new SyncResult("tariff", 1, 1, false));
        assertThat(epoch.current()).isEqualTo(epochAfterFirst);
        assertThat(searchAll()).hasSize(1);
    }

    @Test
    void changedContentAtSameVersionIsAVersionConflictAndKeepsOldText() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 1);
        jdbc.update("UPDATE tariff SET price = ? WHERE product = ?", 50, "A");

        assertThatThrownBy(() -> syncService.sync("tariff", 1))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.documentVersion()).isEqualTo(1);
            assertThat(hit.text()).contains("月费：30 GEL");
        });
        assertThat(store.chunkIds("tariff", 1))
                .contains(Set.of(dbChunkId("tariff", "A", "GE", "shop")));
    }

    @Test
    void staleVersionIsRejectedWithoutChangingTheIndex() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 2);

        assertThatThrownBy(() -> syncService.sync("tariff", 1))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);

        assertThat(search("A", "GE", "shop")).singleElement()
                .extracting(EvidenceHit::documentVersion).isEqualTo(2L);
        assertThat(store.latestVersion("tariff")).hasValue(2);
    }

    @Test
    void mappingFailureLeavesTheWholePreviousVersionIntact() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 1);
        jdbc.update("UPDATE tariff SET price = ? WHERE product = ?", 60, "A");
        insert("B", "GE", "shop", 40, FROM, UNTIL);
        jdbc.update("UPDATE tariff SET product = NULL WHERE product = ?", "B");

        assertThatThrownBy(() -> syncService.sync("tariff", 2))
                .isInstanceOf(BusinessDbMappingException.class);

        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.documentVersion()).isEqualTo(1);
            assertThat(hit.text()).contains("月费：30 GEL");
        });
        assertThat(store.latestVersion("tariff")).hasValue(1);
        assertThat(store.chunkIds("tariff", 2)).isEmpty();
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void atomicIndexPublishFailureLeavesThePreviousVersionIntact() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        syncService.sync("tariff", 1);
        insert("B", "GE", "shop", 40, FROM, UNTIL);
        index.upsert(new IndexedChunk(new EvidenceHit(
                dbChunkId("tariff", "B", "GE", "shop"), 2,
                "row:B|GE|shop", "blocked",
                Map.of("product", "B", "region", "US", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail"));
        jdbc.update("UPDATE tariff SET price = ? WHERE product = ?", 60, "A");

        assertThatThrownBy(() -> syncService.sync("tariff", 2))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.documentVersion()).isEqualTo(1);
            assertThat(hit.text()).contains("月费：30 GEL");
        });
        assertThat(store.chunkIds("tariff", 2)).isEmpty();
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void unknownPlaceholderFailsWithoutPublishingAnything() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        BusinessDbSourceConfig badTemplate = config("产品：{product}；未知：{nope}");
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(badTemplate),
                new JdbcBusinessDbSource(jdbc),
                new IngestService((documentId, filename, content) -> List.of(), index, store,
                        epoch));

        assertThatThrownBy(() -> service.sync("tariff", 1))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("nope");

        assertThat(searchAll()).isEmpty();
        assertThat(store.latestVersion("tariff")).isEmpty();
    }

    @Test
    void rowLimitExceededLeavesThePreviousVersionIntact() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        BusinessDbSourceConfig limited = config(TEMPLATE, 30, 1);
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(limited),
                new JdbcBusinessDbSource(jdbc), ingestService);
        service.sync("tariff", 1);
        insert("B", "GE", "shop", 40, FROM, UNTIL);

        assertThatThrownBy(() -> service.sync("tariff", 2))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("maxRows");

        assertThat(search("A", "GE", "shop")).singleElement()
                .extracting(EvidenceHit::documentVersion).isEqualTo(1L);
        assertThat(store.latestVersion("tariff")).hasValue(1);
        assertThat(store.chunkIds("tariff", 2)).isEmpty();
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void rejectsNulInPrimaryKeyWithoutPublishing() {
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(config(TEMPLATE)),
                (config, since) -> List.of(Map.of(
                        "product", "A\0B",
                        "region", "GE",
                        "channel", "shop",
                        "price", 30,
                        "valid_from", FROM.toString(),
                        "valid_until", UNTIL.toString())),
                ingestService);

        assertThatThrownBy(() -> service.sync("tariff", 1))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("NUL");

        assertThat(searchAll()).isEmpty();
        assertThat(store.latestVersion("tariff")).isEmpty();
    }

    @Test
    void unknownSourceIdIsRejected() {
        assertThatThrownBy(() -> syncService.sync("missing", 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing");
    }

    @Test
    void customDocumentIdIsUsedForTheSnapshotWhileChunkIdsKeepTheSourceId() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        BusinessDbSourceConfig custom = new BusinessDbSourceConfig(
                "tariff", "tariff", null, List.of("product", "region", "channel"),
                TEMPLATE, dimColumns(), "valid_from", "valid_until",
                null, TrustLevel.OFFICIAL, "updated_at", "retail", "shop-tariff", 0, 0);
        IngestService ingestService = new IngestService((documentId, filename, content) ->
                List.of(), index, store, epoch);
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(custom),
                new JdbcBusinessDbSource(jdbc), ingestService);

        SyncResult result = service.sync("tariff", 1);

        assertThat(result.documentId()).isEqualTo("shop-tariff");
        assertThat(store.latestVersion("shop-tariff")).hasValue(1);
        assertThat(searchAll()).singleElement()
                .extracting(EvidenceHit::chunkId)
                .isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
    }

    @Test
    void publishesTrustLevelColumnWhenConfigured() {
        insert("A", "GE", "shop", 30, FROM, UNTIL);
        jdbc.update("UPDATE tariff SET trust_level = ?", "EXPERIENCE");
        BusinessDbSourceConfig withTrust = new BusinessDbSourceConfig(
                "tariff", "tariff", null, List.of("product", "region", "channel"),
                TEMPLATE, dimColumns(), "valid_from", "valid_until",
                "trust_level", TrustLevel.OFFICIAL, "updated_at", "retail", null, 0, 0);
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(withTrust),
                new JdbcBusinessDbSource(jdbc),
                new IngestService((documentId, filename, content) -> List.of(), index, store,
                        epoch));

        service.sync("tariff", 1);

        assertThat(search("A", "GE", "shop")).singleElement()
                .extracting(EvidenceHit::trust).isEqualTo(TrustLevel.EXPERIENCE);
    }

    @Test
    void syncsErrorCodeTableWithItsOwnTemplateAndNullValidityWindow() {
        jdbc.execute("CREATE TABLE error_code (code VARCHAR(16), meaning VARCHAR(128),"
                + " product VARCHAR(32), region VARCHAR(16), channel VARCHAR(16))");
        jdbc.update("INSERT INTO error_code(code, meaning, product, region, channel)"
                + " VALUES (?, ?, ?, ?, ?)", "E01", "套餐不存在", "A", "GE", "shop");
        BusinessDbSourceConfig errorConfig = new BusinessDbSourceConfig(
                "error-code", "error_code", null, List.of("code"),
                "错误码：{code}；说明：{meaning}",
                dimColumns(), null, null,
                null, null, null, "retail", null, 0, 0);
        BusinessDbSyncService service = new BusinessDbSyncService(List.of(errorConfig),
                new JdbcBusinessDbSource(jdbc), ingestService);

        SyncResult result = service.sync("error-code", 1);

        assertThat(result).isEqualTo(new SyncResult("error-code", 1, 1, true));
        assertThat(search("A", "GE", "shop")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(dbChunkId("error-code", "E01"));
            assertThat(hit.text()).isEqualTo("错误码：E01；说明：套餐不存在");
            assertThat(hit.validFrom()).isNull();
            assertThat(hit.validUntil()).isNull();
            assertThat(hit.trust()).isEqualTo(TrustLevel.OFFICIAL);
        });
    }

    private void insert(String product, String region, String channel, int price,
                        Instant validFrom, Instant validUntil) {
        jdbc.update("INSERT INTO tariff(product, region, channel, price, valid_from,"
                        + " valid_until, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                product, region, channel, price,
                validFrom == null ? null : Timestamp.from(validFrom),
                validUntil == null ? null : Timestamp.from(validUntil),
                Timestamp.from(FROM));
    }

    private static BusinessDbSourceConfig config(String template) {
        return config(template, 30, 100_000);
    }

    private static BusinessDbSourceConfig config(String template, int timeout, int maxRows) {
        return new BusinessDbSourceConfig("tariff", "tariff", null,
                List.of("product", "region", "channel"), template,
                dimColumns(), "valid_from", "valid_until",
                null, TrustLevel.OFFICIAL, "updated_at", "retail", null,
                timeout, maxRows);
    }

    private static Map<String, String> dimColumns() {
        return Map.of("product", "product", "region", "region", "channel", "channel");
    }

    private static String dbChunkId(String sourceId, String... pkValues) {
        String json = Arrays.stream(pkValues)
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));
        return "db:" + sourceId + ":"
                + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private List<EvidenceHit> search(String product, String region, String channel) {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "月费多少？", Map.of("product", product, "region", region, "channel", channel),
                AS_OF, 20), Set.of("retail")));
    }

    private List<EvidenceHit> searchAll() {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "月费多少？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, 20), Set.of("retail")));
    }
}
