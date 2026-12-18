package com.rerag.service.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.ingest.IngestValidationException;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.reasoning.LlmResponseException;
import com.rerag.service.reasoning.ModelInvocationException;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class TicketImportServiceTest {

    private static final Instant T1 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant T2 = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");

    private JdbcTemplate jdbc;
    private InMemoryEvidenceIndex index;
    private InMemoryDocumentVersionStore store;
    private InMemoryKnowledgeEpoch epoch;
    private AtomicInteger parserCalls;
    private IngestService ingestService;
    private final Map<String, Function<RawTicket, Optional<ExtractedQa>>> script =
            new HashMap<>();
    private final List<RawTicket> seenTickets = new ArrayList<>();
    private final QaExtractor extractor = ticket -> {
        seenTickets.add(ticket);
        Function<RawTicket, Optional<ExtractedQa>> handler = script.get(ticket.id());
        if (handler == null) {
            throw new AssertionError("Unexpected ticket " + ticket.id());
        }
        return handler.apply(ticket);
    };

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:rerag_tickets_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE tickets ("
                + "id VARCHAR(64), description VARCHAR(1024), resolution VARCHAR(1024),"
                + " updated_at TIMESTAMP, created_at TIMESTAMP,"
                + " knowledge_space VARCHAR(64), product_code VARCHAR(64),"
                + " region VARCHAR(32), channel VARCHAR(32),"
                + " valid_from TIMESTAMP, valid_until TIMESTAMP)");
        index = new InMemoryEvidenceIndex();
        store = new InMemoryDocumentVersionStore();
        epoch = new InMemoryKnowledgeEpoch();
        parserCalls = new AtomicInteger();
        ParserClient unusedParser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            throw new AssertionError("Ticket import must not call the parser client");
        };
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("retail", new SpaceDefinition(
                        List.of("product", "region", "channel"),
                        List.of("product", "region", "channel")))));
        ingestService = new IngestService(unusedParser, index, store, epoch, registry);
    }

    @Test
    void publishesExtractedExperienceEvidenceSearchableWithinGrantedScope() {
        insertTicket("t1", "无法上网怎么办？", "重启光猫后恢复", T1, null, null, null, null,
                null, null);
        script.put("t1", qa("无法上网怎么办？", "光猫故障", "重启光猫并等待上线", 0.9));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result).isEqualTo(new ImportResult(1, 1, 0, 0, 1, true, List.of()));
        String chunkId = expectedChunkId("helpdesk", QuestionNormalizer.normalize("无法上网怎么办？"));
        assertThat(parserCalls).hasValue(0);
        assertThat(epoch.current()).isEqualTo(1);
        assertThat(store.latestVersion("tickets-helpdesk")).hasValue(1);
        assertThat(store.chunkIds("tickets-helpdesk", 1).orElseThrow())
                .containsExactly(chunkId);
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(chunkId);
            assertThat(hit.documentVersion()).isEqualTo(1);
            assertThat(hit.sourceAnchor()).isEqualTo("ticket:t1");
            assertThat(hit.text()).isEqualTo(
                    "问题：无法上网怎么办？\n原因：光猫故障\n解决方案：重启光猫并等待上线");
            assertThat(hit.dimensions()).containsEntry("product", "A")
                    .containsEntry("region", "GE").containsEntry("channel", "shop");
            assertThat(hit.validFrom()).isNull();
            assertThat(hit.validUntil()).isNull();
            assertThat(hit.trust()).isEqualTo(TrustLevel.EXPERIENCE);
        });
        assertThat(search("A", "GE", "shop", "other")).isEmpty();
        assertThat(search("B", "GE", "shop", "retail")).isEmpty();
    }

    @Test
    void ticketOverridesProductRegionChannelAndValidityWithSourceDefaultsAsFallback() {
        Instant from = Instant.parse("2026-03-01T00:00:00Z");
        Instant until = Instant.parse("2026-12-01T00:00:00Z");
        insertTicket("t1", "无法上网", "重启光猫", T1, "retail", "B", "US", "web", from, until);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.8));
        TicketImportService service = service(properties(null, null, false));

        service.importTickets(1);

        assertThat(search("B", "US", "web", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.validFrom()).isEqualTo(from);
            assertThat(hit.validUntil()).isEqualTo(until);
        });
    }

    @Test
    void piiIsRedactedBeforeExtractionAndAgainBeforePublishing() {
        String rawQuestion = "手机 13800138000 邮箱 alice@example.com 证件 110101199003071234 "
                + "无法上网";
        insertTicket("t1", rawQuestion, "联系 13900139000", T1, null, null, null, null, null, null);
        script.put("t1", qa("我的手机 13900139000 无法上网", "邮箱 bob@example.com 通知失败",
                "证件 110101199003071234 重启光猫", 0.9));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.published()).isEqualTo(1);
        assertThat(seenTickets).singleElement().satisfies(ticket -> {
            assertThat(ticket.questionOrDescription())
                    .doesNotContain("13800138000", "alice@example.com",
                            "110101199003071234")
                    .contains("[手机号]", "[邮箱]", "[证件号]");
            assertThat(ticket.resolution()).doesNotContain("13900139000").contains("[手机号]");
        });
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.text())
                    .doesNotContain("13800138000", "13900139000", "alice@example.com",
                            "bob@example.com", "110101199003071234")
                    .contains("[手机号]", "[邮箱]", "[证件号]");
        });
    }

    @Test
    void lowConfidenceExtractionIsSkipped() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.69));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.ticketsRead()).isEqualTo(1);
        assertThat(result.extracted()).isEqualTo(1);
        assertThat(result.skippedLowConfidence()).isEqualTo(1);
        assertThat(result.published()).isZero();
        assertThat(result.errors()).isEmpty();
        assertThat(search("A", "GE", "shop", "retail")).isEmpty();
    }

    @Test
    void explicitSkipAndEmptyResolutionAreIgnoredWithoutError() {
        insertTicket("t1", "你好", "谢谢", T1, null, null, null, null, null, null);
        script.put("t1", ticket -> Optional.empty());
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.ticketsRead()).isEqualTo(1);
        assertThat(result.extracted()).isZero();
        assertThat(result.skippedLowConfidence()).isZero();
        assertThat(result.skippedDuplicate()).isZero();
        assertThat(result.published()).isZero();
        assertThat(result.errors()).isEmpty();
        assertThat(search("A", "GE", "shop", "retail")).isEmpty();
    }

    @Test
    void duplicateNormalizedQuestionsKeepHigherConfidence() {
        insertTicket("t1", "WIFI  无法连接", "重启 A", T1, null, null, null, null, null, null);
        insertTicket("t2", "wifi 无法连接", "重启 B", T2, null, null, null, null, null, null);
        script.put("t1", qa("WIFI  无法连接", "原因 A", "方案 A", 0.75));
        script.put("t2", qa("wifi 无法连接", "原因 B", "方案 B", 0.95));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.extracted()).isEqualTo(2);
        assertThat(result.skippedDuplicate()).isEqualTo(1);
        assertThat(result.published()).isEqualTo(1);
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(
                    expectedChunkId("helpdesk", "wifi 无法连接"));
            assertThat(hit.sourceAnchor()).isEqualTo("ticket:t2");
            assertThat(hit.text()).contains("方案 B").doesNotContain("方案 A");
        });
    }

    @Test
    void duplicateTieBreakersPreferNewerTimestampThenStableSmallerId() {
        insertTicket("t1", "无法上网", "旧方案", T1, null, null, null, null, null, null);
        insertTicket("t2", " 无法上网 ", "新方案", T2, null, null, null, null, null, null);
        insertTicket("b", "套餐变更", "方案 B", T1, null, null, null, null, null, null);
        insertTicket("a", "套餐变更", "方案 A", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "原因", "方案旧", 0.8));
        script.put("t2", qa("无法上网", "原因", "方案新", 0.8));
        script.put("a", qa("套餐变更", "原因", "方案 A", 0.8));
        script.put("b", qa("套餐变更", "原因", "方案 B", 0.8));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.skippedDuplicate()).isEqualTo(2);
        assertThat(result.published()).isEqualTo(2);
        assertThat(search("A", "GE", "shop", "retail"))
                .extracting(EvidenceHit::sourceAnchor)
                .containsExactlyInAnyOrder("ticket:t2", "ticket:a");
    }

    @Test
    void duplicateAgainstPreviouslyPublishedSnapshotKeepsHigherConfidenceOldSolution() {
        insertTicket("t1", "无法上网", "旧方案", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "旧原因", "旧方案", 0.9));
        TicketImportService service = service(properties(null, null, false));
        service.importTickets(1);

        jdbc.update("UPDATE tickets SET resolution = ?, updated_at = ? WHERE id = ?",
                "新工单处理记录", Timestamp.from(T2), "t1");
        script.put("t1", qa("无法上网", "新原因", "新方案", 0.8));
        ImportResult result = service.importTickets(2);

        assertThat(result.extracted()).isEqualTo(1);
        assertThat(result.skippedDuplicate()).isEqualTo(1);
        assertThat(result.published()).isEqualTo(1);
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.documentVersion()).isEqualTo(2);
            assertThat(hit.text()).contains("旧方案").doesNotContain("新方案");
        });
    }

    @Test
    void confidenceEqualToMinConfidenceIsPublished() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.7));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.extracted()).isEqualTo(1);
        assertThat(result.skippedLowConfidence()).isZero();
        assertThat(result.published()).isEqualTo(1);
        assertThat(search("A", "GE", "shop", "retail")).hasSize(1);
    }

    @Test
    void unchangedTicketsReuseCachedExtractionWithoutCallingTheExtractor() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        insertTicket("t2", "套餐变更", "提交流程", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        script.put("t2", qa("套餐变更", "流程过时", "提交流程", 0.9));
        TicketImportService service = service(properties(null, null, false));
        service.importTickets(1);
        seenTickets.clear();

        ImportResult result = service.importTickets(2);

        assertThat(seenTickets).isEmpty();
        assertThat(result.ticketsRead()).isEqualTo(2);
        assertThat(result.extracted()).isEqualTo(2);
        assertThat(result.published()).isEqualTo(2);
        assertThat(result.errors()).isEmpty();
        assertThat(search("A", "GE", "shop", "retail"))
                .extracting(EvidenceHit::sourceAnchor)
                .containsExactlyInAnyOrder("ticket:t1", "ticket:t2");
        assertThat(search("A", "GE", "shop", "retail"))
                .allSatisfy(hit -> assertThat(hit.documentVersion()).isEqualTo(2L));
    }

    @Test
    void changedTicketReExtractsWhileUnchangedTicketReusesCacheAndSnapshotStaysComplete() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        insertTicket("t2", "套餐变更", "提交流程", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        script.put("t2", qa("套餐变更", "流程过时", "提交流程", 0.9));
        TicketImportService service = service(properties(null, null, false));
        service.importTickets(1);
        seenTickets.clear();

        jdbc.update("UPDATE tickets SET resolution = ?, updated_at = ? WHERE id = ?",
                "更换光猫", Timestamp.from(T2), "t1");
        script.put("t1", qa("无法上网", "光猫硬件故障", "更换光猫", 0.9));
        script.put("t2", ticket -> {
            throw new AssertionError("unchanged ticket t2 should use the cache");
        });
        ImportResult result = service.importTickets(2);

        assertThat(seenTickets).extracting(RawTicket::id).containsExactly("t1");
        assertThat(result.errors()).isEmpty();
        assertThat(result.extracted()).isEqualTo(2);
        assertThat(result.published()).isEqualTo(2);
        assertThat(search("A", "GE", "shop", "retail")).hasSize(2);
        assertThat(search("A", "GE", "shop", "retail"))
                .filteredOn(hit -> hit.sourceAnchor().equals("ticket:t1"))
                .singleElement().satisfies(hit -> {
                    assertThat(hit.sourceAnchor()).isEqualTo("ticket:t1");
                    assertThat(hit.text()).contains("更换光猫");
                });
    }

    @Test
    void mappingValidationFailureUsesStableMappingErrorCode() {
        insertTicket("t1", "无法上网", "重启光猫", T1, "other", null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.published()).isZero();
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.ticketId()).isEqualTo("t1");
            assertThat(error.errorCode()).isEqualTo("RERAG_TICKET_MAPPING_FAILED");
        });
    }

    @Test
    void sourceDatabaseFailureIsWrappedAsRetryableSourceUnavailable() {
        TicketSource failingSource = since -> {
            throw new IllegalStateException("connection refused");
        };
        TicketImportService service = new TicketImportService(failingSource, extractor,
                ingestService, properties(null, null, false));

        assertThatThrownBy(() -> service.importTickets(1))
                .isInstanceOf(TicketImportException.class)
                .satisfies(failure -> assertThat(((ReragException) failure).getCode())
                        .isEqualTo("RERAG_TICKET_SOURCE_UNAVAILABLE"))
                .hasCauseInstanceOf(IllegalStateException.class);

        assertThat(search("A", "GE", "shop", "retail")).isEmpty();
        assertThat(store.latestVersion("tickets-helpdesk")).isEmpty();
    }

    @Test
    void sourceRowMappingFailureIsReportedWithMappingFailedCode() {
        TicketSource badSource = since -> {
            throw new TicketMappingException("bad ticket row");
        };
        TicketImportService service = new TicketImportService(badSource, extractor,
                ingestService, properties(null, null, false));

        assertThatThrownBy(() -> service.importTickets(1))
                .isInstanceOf(TicketImportException.class)
                .satisfies(failure -> assertThat(((ReragException) failure).getCode())
                        .isEqualTo("RERAG_TICKET_MAPPING_FAILED"));
    }

    @Test
    void ticketIdIsRedactedInSourceAnchorAndErrorResults() {
        insertTicket("t-13800138000", "无法上网", "重启光猫", T1, null, null, null, null, null,
                null);
        insertTicket("t-13900139000", "坏工单", "坏", T1, null, null, null, null, null, null);
        script.put("t-13800138000", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        script.put("t-13900139000", ticket -> {
            throw new LlmResponseException("处理失败 13800138000");
        });
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.ticketId()).isEqualTo("t-[手机号]");
            assertThat(error.message()).doesNotContain("13800138000").contains("[手机号]");
        });
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.sourceAnchor()).isEqualTo("ticket:t-[手机号]");
            assertThat(hit.sourceAnchor()).doesNotContain("13800138000");
        });
    }

    @Test
    void perTicketFailureIsCollectedAndOtherTicketsStillPublish() {
        insertTicket("t1", "坏工单", "坏", T1, null, null, null, null, null, null);
        insertTicket("t2", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        script.put("t1", ticket -> {
            throw new LlmResponseException("model returned malformed JSON");
        });
        script.put("t2", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.ticketsRead()).isEqualTo(2);
        assertThat(result.extracted()).isEqualTo(1);
        assertThat(result.published()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.ticketId()).isEqualTo("t1");
            assertThat(error.errorCode()).isEqualTo(LlmResponseException.ERROR_CODE);
            assertThat(error.message()).isNotBlank();
        });
        assertThat(search("A", "GE", "shop", "retail")).singleElement()
                .extracting(EvidenceHit::sourceAnchor)
                .isEqualTo("ticket:t2");
    }

    @Test
    void transportFailureIsAlsoCollectedAsPerTicketError() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        script.put("t1", ticket -> {
            throw new ModelInvocationException("gateway down", new IllegalStateException());
        });
        TicketImportService service = service(properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.ticketId()).isEqualTo("t1");
            assertThat(error.errorCode()).isEqualTo(ModelInvocationException.ERROR_CODE);
        });
    }

    @Test
    void failOnTicketErrorAbortsTheBatchWithoutPublishing() {
        insertTicket("t1", "坏工单", "坏", T1, null, null, null, null, null, null);
        insertTicket("t2", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        script.put("t1", ticket -> {
            throw new LlmResponseException("bad output");
        });
        script.put("t2", qa("无法上网", "光猫故障", "重启光猫", 0.9));
        TicketImportService service = service(properties(null, null, true));

        assertThatThrownBy(() -> service.importTickets(1))
                .isInstanceOf(TicketImportException.class)
                .satisfies(failure -> assertThat(((ReragException) failure).getCode())
                        .isEqualTo(TicketImportException.ERROR_CODE_TICKET))
                .hasCauseInstanceOf(LlmResponseException.class);

        assertThat(search("A", "GE", "shop", "retail")).isEmpty();
        assertThat(store.latestVersion("tickets-helpdesk")).isEmpty();
        assertThat(epoch.current()).isZero();
    }

    @Test
    void snapshotVersionTwoReplacesUpdatedQaAndWithdrawsRemovedTickets() {
        insertTicket("t1", "无法上网", "旧方案", T1, null, null, null, null, null, null);
        insertTicket("t2", "套餐变更", "旧流程", T1, null, null, null, null, null, null);
        script.put("t1", qa("无法上网", "光猫故障", "旧方案", 0.9));
        script.put("t2", qa("套餐变更", "流程过时", "旧流程", 0.9));
        TicketImportService service = service(properties(null, null, false));
        service.importTickets(1);
        String q1Chunk = expectedChunkId("helpdesk", "无法上网");
        assertThat(search("A", "GE", "shop", "retail")).hasSize(2);

        jdbc.update("DELETE FROM tickets WHERE id = ?", "t2");
        jdbc.update("UPDATE tickets SET resolution = ?, updated_at = ? WHERE id = ?",
                "新方案", Timestamp.from(T2), "t1");
        script.put("t1", qa("无法上网", "光猫故障", "新方案", 0.9));
        ImportResult result = service.importTickets(2);

        assertThat(result.ticketsRead()).isEqualTo(1);
        assertThat(result.published()).isEqualTo(1);
        assertThat(result.changed()).isTrue();
        assertThat(store.chunkIds("tickets-helpdesk", 2).orElseThrow())
                .containsExactly(q1Chunk);
        assertThat(store.chunkIds("tickets-helpdesk", 1).orElseThrow()).hasSize(2);
        assertThat(search("A", "GE", "shop", "retail")).singleElement().satisfies(hit -> {
            assertThat(hit.chunkId()).isEqualTo(q1Chunk);
            assertThat(hit.documentVersion()).isEqualTo(2);
            assertThat(hit.text()).contains("新方案").doesNotContain("旧方案");
        });
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void malformedLlmResponseIsCollectedAsPerTicketContractError() {
        insertTicket("t1", "无法上网", "重启光猫", T1, null, null, null, null, null, null);
        StubChatModel model = new StubChatModel("not json");
        QaExtractor llmExtractor = new LlmQaExtractor(ChatClient.builder(model.model()).build());
        TicketImportService service = new TicketImportService(
                new JdbcTicketSource(jdbc, properties(null, null, false)),
                llmExtractor, ingestService, properties(null, null, false));

        ImportResult result = service.importTickets(1);

        assertThat(result.ticketsRead()).isEqualTo(1);
        assertThat(result.published()).isZero();
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.ticketId()).isEqualTo("t1");
            assertThat(error.errorCode()).isEqualTo(LlmResponseException.ERROR_CODE);
        });
        assertThat(search("A", "GE", "shop", "retail")).isEmpty();
    }

    @Test
    void legacyTicketDefaultsFailClosedInAGenericDimensionSpace() {
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("travel", new SpaceDefinition(
                        List.of("city", "employeeLevel"), List.of("city", "employeeLevel")))));
        ParserClient unusedParser = (documentId, filename, content) -> {
            throw new AssertionError("Ticket import must not call the parser client");
        };
        ingestService = new IngestService(unusedParser, index, store, epoch, registry);
        insertTicket("t1", "无法上网怎么办？", "重启光猫后恢复", T1, null, null, null, null,
                null, null);
        script.put("t1", qa("无法上网怎么办？", "光猫故障", "重启光猫并等待上线", 0.9));
        TicketProperties travelProperties = new TicketProperties("helpdesk", "tickets", null,
                "id", "description", "resolution", "updated_at", "created_at",
                "knowledge_space",
                Map.of("product", "product_code", "region", "region", "channel", "channel"),
                "valid_from", "valid_until", "travel",
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null, null,
                0, 0, null, false);

        assertThatThrownBy(() -> service(travelProperties).importTickets(1))
                .isInstanceOf(TicketImportException.class)
                .satisfies(exception -> {
                    TicketImportException failure = (TicketImportException) exception;
                    assertThat(failure.getCode()).isEqualTo(
                            TicketImportException.ERROR_CODE_MAPPING_FAILED);
                    assertThat(failure.getMessage()).contains("dimension");
                });
        assertThat(index.search(new EvidenceQuery(new EvidenceQuery.Request("无法上网怎么办？",
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, 20), Set.of("travel")))).isEmpty();
        assertThat(store.latestVersion("tickets-helpdesk")).isEmpty();
    }

    @Test
    void rejectsNonPositiveVersionBeforeFetching() {
        TicketImportService service = service(properties(null, null, false));

        assertThatThrownBy(() -> service.importTickets(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("version");
        assertThat(seenTickets).isEmpty();
    }

    private TicketImportService service(TicketProperties properties) {
        return new TicketImportService(new JdbcTicketSource(jdbc, properties), extractor,
                ingestService, properties);
    }

    private List<EvidenceHit> search(String product, String region, String channel, String space) {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "无法上网怎么办？",
                Map.of("product", product, "region", region, "channel", channel),
                AS_OF, 20), Set.of(space)));
    }

    private void insertTicket(String id, String description, String resolution, Instant updatedAt,
                              String knowledgeSpace, String productCode, String region,
                              String channel, Instant validFrom, Instant validUntil) {
        jdbc.update("INSERT INTO tickets(id, description, resolution, updated_at, created_at,"
                        + " knowledge_space, product_code, region, channel, valid_from,"
                        + " valid_until) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, description, resolution, Timestamp.from(updatedAt), Timestamp.from(updatedAt),
                knowledgeSpace, productCode, region, channel,
                validFrom == null ? null : Timestamp.from(validFrom),
                validUntil == null ? null : Timestamp.from(validUntil));
    }

    private static TicketProperties properties(Double minConfidence, String textTemplate,
                                               boolean failOnTicketError) {
        return new TicketProperties("helpdesk", "tickets", null, "id", "description",
                "resolution", "updated_at", "created_at", "knowledge_space",
                Map.of("product", "product_code", "region", "region", "channel", "channel"),
                "valid_from", "valid_until", "retail",
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, textTemplate, 0, 0, minConfidence, failOnTicketError);
    }

    private static Function<RawTicket, Optional<ExtractedQa>> qa(String question, String cause,
                                                                 String solution, double confidence) {
        ExtractedQa extracted = new ExtractedQa(question, cause, solution, confidence);
        return ticket -> Optional.of(extracted);
    }

    private static String expectedChunkId(String sourceId, String normalizedQuestion) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalizedQuestion.getBytes(StandardCharsets.UTF_8));
            return "ticket:" + sourceId + ":" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
