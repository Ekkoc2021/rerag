package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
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

class GenericSpaceIngestTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-02-01T00:00:00Z");

    private final InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
    private final InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();

    private static KnowledgeSpaceSchemaRegistry travelRegistry() {
        return KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(Map.of(
                "travel", new SpaceDefinition(
                        List.of("city", "employeeLevel", "expenseType"),
                        List.of("city", "employeeLevel")))));
    }

    private IngestService service(KnowledgeSpaceSchemaRegistry registry,
                                  int[] parserCalls) {
        ParserClient parser = (documentId, filename, content) -> {
            parserCalls[0]++;
            return List.of(new ParsedChunk("c1", "PARAGRAPH", List.of(), "正文", "L1-L1"));
        };
        return new IngestService(parser, index, store, epoch, registry);
    }

    @Test
    void genericRowsValidateEveryChunkDimensionBeforePublishing() {
        IngestService service = service(travelRegistry(), new int[1]);
        DocumentMetadata sentinel = new DocumentMetadata("travel-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of(), null, null);

        service.publishRows(sentinel, List.of(chunk("travel-doc:ok", 1, "travel",
                Map.of("city", "Tbilisi", "employeeLevel", "gold"), "50 GEL")));
        assertThat(search(travelRegistry())).extracting(EvidenceHit::chunkId)
                .containsExactly("travel-doc:ok");

        DocumentMetadata next = new DocumentMetadata("travel-doc", 2, "travel",
                TrustLevel.OFFICIAL, Map.of(), null, null);
        assertThatThrownBy(() -> service.publishRows(next, List.of(
                chunk("travel-doc:missing", 2, "travel", Map.of("city", "Tbilisi"),
                        "50 GEL"))))
                .isInstanceOf(IngestValidationException.class)
                .hasMessageContaining("employeeLevel");
        assertThatThrownBy(() -> service.publishRows(next, List.of(
                chunk("travel-doc:unknown", 2, "travel",
                        Map.of("city", "Tbilisi", "employeeLevel", "gold", "product", "A"),
                        "50 GEL"))))
                .isInstanceOf(IngestValidationException.class)
                .hasMessageContaining("product");

        assertThat(index.search(new EvidenceQuery(new EvidenceQuery.Request("餐费",
                Map.of("city", "Tbilisi", "employeeLevel", "gold"), AS_OF, 10),
                Set.of("travel")))).extracting(EvidenceHit::documentVersion)
                .containsExactly(1L);
        assertThat(store.latestVersion("travel-doc")).hasValue(1);
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void legacyStructuredRowsStillPassInTheDefaultLegacySpace() {
        IngestService service = new IngestService(
                (documentId, filename, content) -> List.of(), index, store, epoch);
        DocumentMetadata sentinel = new DocumentMetadata("tariff-doc", 1, "retail",
                TrustLevel.OFFICIAL, Map.of(), null, null);
        IndexedChunk row = new IndexedChunk(new EvidenceHit("tariff-doc:row", 1, "row:1",
                "30 GEL", Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail");

        service.publishRows(sentinel, List.of(row));

        assertThat(index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "月费多少？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, 10), Set.of("retail"))))
                .containsExactly(row.hit());
    }

    @Test
    void legacyWikiOrTicketDocumentsFailClosedInAGenericSpace() {
        int[] parserCalls = {0};
        IngestService service = service(travelRegistry(), parserCalls);
        DocumentMetadata legacyMetadata = new DocumentMetadata("legacy-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null);

        assertThatThrownBy(() -> service.ingest(legacyMetadata, "page.md", "# 内容"))
                .isInstanceOf(IngestValidationException.class);
        assertThat(parserCalls[0]).isZero();

        DocumentMetadata sentinel = new DocumentMetadata("legacy-rows", 1, "travel",
                TrustLevel.OFFICIAL, Map.of(), null, null);
        IndexedChunk legacyRow = new IndexedChunk(new EvidenceHit("legacy-rows:r1", 1, "row:1",
                "内容", Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "travel");
        assertThatThrownBy(() -> service.publishRows(sentinel, List.of(legacyRow)))
                .isInstanceOf(IngestValidationException.class);
        assertThat(store.latestVersion("legacy-rows")).isEmpty();
    }

    @Test
    void emptySnapshotsStillValidateMetadataDimensionsAgainstTheSchema() {
        IngestService service = service(travelRegistry(), new int[1]);
        DocumentMetadata unknown = new DocumentMetadata("empty-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of("unknown", "x"), null, null);
        DocumentMetadata missingRequired = new DocumentMetadata("empty-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of("city", "Tbilisi"), null, null);

        assertThatThrownBy(() -> service.publishRows(unknown, List.of()))
                .isInstanceOf(IngestValidationException.class)
                .hasMessageContaining("unknown");
        assertThatThrownBy(() -> service.publishRows(missingRequired, List.of()))
                .isInstanceOf(IngestValidationException.class)
                .hasMessageContaining("employeeLevel");
        assertThat(store.latestVersion("empty-doc")).isEmpty();

        DocumentMetadata sentinel = new DocumentMetadata("empty-doc", 1, "travel",
                TrustLevel.OFFICIAL, Map.of(), null, null);
        service.publishRows(sentinel, List.of());
        assertThat(store.latestVersion("empty-doc")).hasValue(1);
    }

    private List<EvidenceHit> search(KnowledgeSpaceSchemaRegistry registry) {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "餐费多少？", Map.of("city", "Tbilisi", "employeeLevel", "gold"), AS_OF, 10),
                Set.of("travel")));
    }

    private static IndexedChunk chunk(String chunkId, long version, String space,
                                      Map<String, String> dimensions, String text) {
        return new IndexedChunk(new EvidenceHit(chunkId, version, "row:" + chunkId, text,
                dimensions, FROM, UNTIL, TrustLevel.OFFICIAL), space);
    }
}
