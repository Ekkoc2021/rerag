package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class IngestServiceTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-02-01T00:00:00Z");
    private static final DocumentMetadata V1 = metadata(1);
    private static final DocumentMetadata V2 = metadata(2);
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private static final KnowledgeSpaceSchemaRegistry REGISTRY =
            KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(Map.of(
                    "retail", new SpaceDefinition(
                            List.of("product", "region", "channel"),
                            List.of("product", "region", "channel")))));

    private IngestService service(ParserClient parser, ChunkIndexWriter writer) {
        return service(parser, writer, new InMemoryDocumentVersionStore());
    }

    private IngestService service(ParserClient parser, ChunkIndexWriter writer,
                                  DocumentVersionStore store) {
        return service(parser, writer, store, epoch);
    }

    private static IngestService service(ParserClient parser, ChunkIndexWriter writer,
                                         DocumentVersionStore store, KnowledgeEpoch epoch) {
        return new IngestService(parser, writer, store, epoch, REGISTRY);
    }

    @Test
    void ingestsParserChunksWithMetadataAndPreservesWhitespaceSchemeContent() {
        String content = "  # 手册\r\n\t适用条件： 仅限 营业厅 \r\n";
        AtomicReference<String> receivedContent = new AtomicReference<>();
        ParserClient parser = (documentId, filename, text) -> {
            assertThat(documentId).isEqualTo("doc-7");
            assertThat(filename).isEqualTo("manual.md");
            receivedContent.set(text);
            return List.of(
                    new ParsedChunk("chunk-a", "PARAGRAPH", List.of("手册", "办理"),
                            "  首段  \n", "L1-L2"),
                    new ParsedChunk("chunk-b", "TABLE_ROW", List.of(),
                            "表头: 套餐; 月费\n基础: 30 GEL", "L4-L4"));
        };
        RecordingWriter writer = new RecordingWriter();

        service(parser, writer, new InMemoryDocumentVersionStore())
                .ingest(V1, "manual.md", content);

        assertThat(receivedContent.get()).isEqualTo(content);
        assertThat(writer.published).hasSize(2);
        assertThat(writer.published.get(0)).isEqualTo(new IndexedChunk(new EvidenceHit(
                "doc-7:chunk-a", 1, "手册/办理#L1-L2", "  首段  \n",
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail"));
        assertThat(writer.published.get(1)).isEqualTo(new IndexedChunk(new EvidenceHit(
                "doc-7:chunk-b", 1, "L4-L4", "表头: 套餐; 月费\n基础: 30 GEL",
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail"));
    }

    @Test
    void rejectsMetadataMissingRequiredDimensionBeforeCallingParser() {
        DocumentMetadata metadata = new DocumentMetadata("doc-7", 1, "retail",
                TrustLevel.OFFICIAL, Map.of("region", "GE", "channel", "shop"), FROM, UNTIL);
        AtomicInteger parserCalls = new AtomicInteger();
        RecordingWriter writer = new RecordingWriter();
        ParserClient parser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            return List.of(chunk("c1", "正文"));
        };

        assertThatThrownBy(() -> service(parser, writer, new InMemoryDocumentVersionStore())
                .ingest(metadata, "manual.md", "正文"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("product");

        assertThat(parserCalls).hasValue(0);
        assertThat(writer.published).isEmpty();
    }

    @Test
    void parserFailureLeavesIndexAndVersionStoreUnchanged() {
        ParserClient parser = (documentId, filename, content) -> {
            throw new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE, "down");
        };
        RecordingWriter writer = new RecordingWriter();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();

        assertThatThrownBy(() -> service(parser, writer, store)
                .ingest(V1, "manual.md", "正文"))
                .isInstanceOf(ParserClientException.class);
        assertThat(writer.published).isEmpty();
        assertThat(writer.withdrawals).isEmpty();
        assertThat(store.chunkIds("doc-7", 1)).isEmpty();
    }

    @Test
    void rejectsBlankChunksAndDuplicateChunkIdsWithoutWriting() {
        RecordingWriter writer = new RecordingWriter();
        ParserClient empty = (documentId, filename, content) -> List.of();
        assertThatThrownBy(() -> ingest(empty, writer, V1, "manual.md", "正文"))
                .isInstanceOf(IllegalArgumentException.class);

        ParserClient blankText = (documentId, filename, content) ->
                List.of(new ParsedChunk("c1", "PARAGRAPH", List.of(), " \t\n", "L1-L1"));
        assertThatThrownBy(() -> ingest(blankText, writer, V1, "manual.md", "正文"))
                .isInstanceOf(IllegalArgumentException.class);

        ParserClient duplicateIds = (documentId, filename, content) -> List.of(
                new ParsedChunk("same", "PARAGRAPH", List.of(), "one", "L1-L1"),
                new ParsedChunk("same", "PARAGRAPH", List.of(), "two", "L2-L2"));
        assertThatThrownBy(() -> ingest(duplicateIds, writer, V1, "manual.md", "正文"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(writer.published).isEmpty();
        assertThat(writer.withdrawals).isEmpty();
    }

    @Test
    void validatesMetadataFilenameContentExtensionAndSizeBeforeCallingParser() {
        AtomicInteger parserCalls = new AtomicInteger();
        ParserClient parser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            return List.of(chunk("c1", "正文"));
        };
        IngestService service = service(parser, new RecordingWriter(),
                new InMemoryDocumentVersionStore());

        assertThatThrownBy(() -> service.ingest(null, "manual.md", "正文"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingest(V1, " ", "正文"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingest(V1, null, "正文"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingest(V1, "manual.md", " \r\n\t"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingest(V1, "manual.md", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingest(V1, "price.pdf", "正文"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingest(V1, "manual.md.exe", "正文"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingest(V1, "no-extension", "正文"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingest(V1, "manual.md",
                "价".repeat(2 * 1024 * 1024 / 3 + 1)))
                .isInstanceOf(IngestTooLargeException.class);

        assertThat(parserCalls).hasValue(0);
    }

    @Test
    void acceptsSupportedExtensionsCaseInsensitively() {
        AtomicInteger parserCalls = new AtomicInteger();
        ParserClient parser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            return List.of(chunk("c1", "正文"));
        };
        IngestService service = service(parser, new RecordingWriter(),
                new InMemoryDocumentVersionStore());

        service.ingest(V1, "MANUAL.MD", "正文");
        service.ingest(V1, "guide.markdown", "正文");
        service.ingest(V1, "notes.TXT", "正文");

        assertThat(parserCalls).hasValue(3);
    }

    @Test
    void idempotentReingestOfSameVersionAndContentDoesNotDuplicate() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        ParserClient parser = (documentId, filename, content) ->
                List.of(chunk("c1", "30 GEL"));
        IngestService service = service(parser, index, store);

        service.ingest(V1, "manual.md", "正文");
        service.ingest(V1, "manual.md", "正文");

        assertThat(search(index)).containsExactly(hit("doc-7:c1", 1, "30 GEL"));
        assertThat(store.chunkIds("doc-7", 1)).contains(Set.of("doc-7:c1"));
    }

    @Test
    void sameVersionReingestWithChangedStableChunkIdsIsRejectedWithoutWriting() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        ParserClient parser = (documentId, filename, content) -> {
            String id = content.contains("30 GEL") ? "base-30" : "base-60";
            return List.of(new ParsedChunk(id, "PARAGRAPH", List.of(), content, "L1-L1"));
        };
        IngestService service = service(parser, index, store);
        service.ingest(V1, "manual.md", "base:30 GEL");

        assertThatThrownBy(() -> service.ingest(V1, "manual.md", "base:60 GEL"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search(index)).containsExactly(hit("doc-7:base-30", 1, "base:30 GEL"));
        assertThat(store.chunkIds("doc-7", 1)).contains(Set.of("doc-7:base-30"));
    }

    @Test
    void higherVersionWithSameChunkIdSupersedesPreviousVersion() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        ParserClient parser = (documentId, filename, content) ->
                List.of(chunk("c1", content));
        IngestService service = service(parser, index, new InMemoryDocumentVersionStore());
        service.ingest(V1, "manual.md", "10 GEL");
        assertThat(search(index)).extracting(EvidenceHit::text).containsExactly("10 GEL");

        service.ingest(V2, "manual.md", "30 GEL");

        assertThat(search(index)).containsExactly(hit("doc-7:c1", 2, "30 GEL"));
    }

    @Test
    void versionLowerThanTheRecordedLatestIsRejectedWithoutChangingTheIndex() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        IngestService service = service(linesParser(), index, store);
        service.ingest(V1, "manual.md", "base:基础 30 GEL\nupgrade:升级 45 GEL");
        service.ingest(metadata(3), "manual.md", "base:基础 30 GEL\nnew:新增");

        assertThatThrownBy(() -> service.ingest(V2, "manual.md", "old:旧内容"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);

        assertThat(search(index)).containsExactlyInAnyOrder(
                lineHit("doc-7:base", 3, "基础 30 GEL"),
                lineHit("doc-7:new", 3, "新增"));
        assertThat(store.latestVersion("doc-7")).hasValue(3);
        assertThat(store.chunkIds("doc-7", 2)).isEmpty();
    }

    @Test
    void versionSnapshotWithdrawsRowsDeletedFromTheNewVersion() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service(linesParser(), index,
                new InMemoryDocumentVersionStore());

        service.ingest(V1, "manual.md", "base:基础 30 GEL\nupgrade:升级 45 GEL");
        assertThat(search(index)).extracting(EvidenceHit::chunkId)
                .containsExactlyInAnyOrder("doc-7:base", "doc-7:upgrade");

        service.ingest(V2, "manual.md", "base:基础 30 GEL");

        assertThat(search(index)).containsExactly(lineHit("doc-7:base", 2, "基础 30 GEL"));
    }

    @Test
    void unchangedRowKeepsItsChunkIdAndIdWhileAddedOrModifiedRowsTakeEffect() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service(linesParser(), index,
                new InMemoryDocumentVersionStore());
        service.ingest(V1, "manual.md", "base:基础 30 GEL\nupgrade:升级 45 GEL");

        service.ingest(V2, "manual.md",
                "base:基础 30 GEL\nupgrade2:升级 60 GEL\nadd:新增 90 GEL");

        assertThat(search(index)).containsExactlyInAnyOrder(
                lineHit("doc-7:base", 2, "基础 30 GEL"),
                lineHit("doc-7:upgrade2", 2, "升级 60 GEL"),
                lineHit("doc-7:add", 2, "新增 90 GEL"));
    }

    @Test
    void atomicPublishFailureKeepsEntireOldVersionAndHealthyRetryAppliesTheNewVersion() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        IngestService service = service(linesParser(), index, store);
        service.ingest(V1, "manual.md", "base:基础 30 GEL\nupgrade:升级 45 GEL");
        // A pre-existing version-2 row with product B conflicts with the incoming product-A
        // chunk, but is not visible to the product-A search used below.
        index.upsert(new IndexedChunk(new EvidenceHit("doc-7:conflict", 2, "L1-L1", "blocked",
                Map.of("product", "B", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL), "retail"));

        assertThatThrownBy(() -> service.ingest(V2, "manual.md",
                "base:基础 30 GEL\nconflict:冲突\nnew:新增"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search(index)).containsExactlyInAnyOrder(
                lineHit("doc-7:base", 1, "基础 30 GEL"),
                lineHit("doc-7:upgrade", 1, "升级 45 GEL"));
        assertThat(store.chunkIds("doc-7", 2)).isEmpty();

        service.ingest(V2, "manual.md", "base:基础 30 GEL\nnew:新增");

        assertThat(search(index)).containsExactlyInAnyOrder(
                lineHit("doc-7:base", 2, "基础 30 GEL"),
                lineHit("doc-7:new", 2, "新增"));
    }

    @Test
    void withdrawWorksFromANewServiceInstanceUsingTheSharedVersionStore() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        IngestService publisher = service(linesParser(), index, store);
        publisher.ingest(V1, "manual.md", "base:基础 30 GEL\nupgrade:升级 45 GEL");
        assertThat(search(index)).hasSize(2);

        IngestService restarted = service(linesParser(), index, store);
        restarted.withdraw("doc-7", 1);

        assertThat(search(index)).isEmpty();
    }

    @Test
    void parserTextDifferenceAtSameVersionIsAVersionConflict() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), index, new InMemoryDocumentVersionStore());
        service.ingest(V1, "manual.md", "30 GEL");

        assertThatThrownBy(() -> service.ingest(V1, "manual.md", "30 GEL "))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search(index)).containsExactly(hit("doc-7:c1", 1, "30 GEL"));
    }

    @Test
    void idempotentReplayReportsUnchangedAndNewVersionReportsChanged() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), index, new InMemoryDocumentVersionStore());

        PublishResult first = service.ingest(V1, "manual.md", "30 GEL");
        PublishResult replay = service.ingest(V1, "manual.md", "30 GEL");
        PublishResult next = service.ingest(V2, "manual.md", "30 GEL");

        assertThat(first.changed()).isTrue();
        assertThat(first.chunkIds()).contains("doc-7:c1");
        assertThat(replay.changed()).isFalse();
        assertThat(replay.chunkIds()).contains("doc-7:c1");
        assertThat(next.changed()).isTrue();
    }

    @Test
    void replayingAnOlderWithdrawnVersionReportsWithdrawnBeforeStale() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), index, new InMemoryDocumentVersionStore());
        service.ingest(V1, "manual.md", "30 GEL");
        service.ingest(V2, "manual.md", "30 GEL");
        service.withdraw("doc-7", 1);

        assertThatThrownBy(() -> service.ingest(V1, "manual.md", "30 GEL"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_WITHDRAWN);
    }

    @Test
    void metadataOnlyChangeAtSameVersionIsAVersionConflict() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), index, new InMemoryDocumentVersionStore());
        DocumentMetadata otherRegion = new DocumentMetadata("doc-7", 1, "retail",
                TrustLevel.OFFICIAL, Map.of("product", "A", "region", "US", "channel", "shop"),
                FROM, UNTIL);
        service.ingest(V1, "manual.md", "30 GEL");

        assertThatThrownBy(() -> service.ingest(otherRegion, "manual.md", "30 GEL"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);

        assertThat(search(index)).containsExactly(hit("doc-7:c1", 1, "30 GEL"));
    }

    @Test
    void withdrawnVersionCannotBePublishedAgainAtTheSameVersion() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), index, new InMemoryDocumentVersionStore());
        service.ingest(V1, "manual.md", "30 GEL");
        service.withdraw("doc-7", 1);

        assertThatThrownBy(() -> service.ingest(V1, "manual.md", "30 GEL"))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_WITHDRAWN);

        service.ingest(V2, "manual.md", "30 GEL");
        assertThat(search(index)).containsExactly(hit("doc-7:c1", 2, "30 GEL"));
    }

    @Test
    void withdrawRejectsUnknownVersionInsteadOfUsingDocumentIdAsChunkId() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service(linesParser(), index,
                new InMemoryDocumentVersionStore());

        assertThatThrownBy(() -> service.withdraw("doc-7", 9))
                .isInstanceOf(ReragException.class)
                .hasMessageContaining("doc-7")
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_NOT_FOUND);
    }

    @Test
    void withdrawValidatesArguments() {
        IngestService service = service(linesParser(), new RecordingWriter(),
                new InMemoryDocumentVersionStore());
        assertThatThrownBy(() -> service.withdraw(" ", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.withdraw("doc-7", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.withdraw(null, 1)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void changedPublishBumpsTheKnowledgeEpochButAnIdempotentReplayDoesNot() {
        InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
        IngestService service = service((documentId, filename, content) ->
                List.of(chunk("c1", content)), new RecordingWriter(),
                new InMemoryDocumentVersionStore(), epoch);

        service.ingest(V1, "manual.md", "30 GEL");
        assertThat(epoch.current()).isEqualTo(1);

        service.ingest(V1, "manual.md", "30 GEL");
        assertThat(epoch.current()).isEqualTo(1);

        service.ingest(V2, "manual.md", "30 GEL");
        assertThat(epoch.current()).isEqualTo(2);
    }

    @Test
    void withdrawBumpsTheKnowledgeEpoch() {
        InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        IngestService service = service(linesParser(), index,
                new InMemoryDocumentVersionStore(), epoch);
        service.ingest(V1, "manual.md", "base:基础 30 GEL");
        assertThat(epoch.current()).isEqualTo(1);

        service.withdraw("doc-7", 1);

        assertThat(epoch.current()).isEqualTo(2);
    }

    private static void ingest(ParserClient parser, ChunkIndexWriter writer,
                               DocumentMetadata metadata, String filename, String content) {
        service(parser, writer, new InMemoryDocumentVersionStore(), new InMemoryKnowledgeEpoch())
                .ingest(metadata, filename, content);
    }

    private static ParserClient linesParser() {
        return (documentId, filename, content) -> content.lines()
                .filter(line -> !line.isBlank())
                .map(line -> {
                    String[] parts = line.split(":", 2);
                    return new ParsedChunk(parts[0], "TABLE_ROW", List.of("资费"),
                            parts[1], "L1-L1");
                })
                .toList();
    }

    private static ParsedChunk chunk(String id, String text) {
        return new ParsedChunk(id, "PARAGRAPH", List.of(), text, "L1-L1");
    }

    private static EvidenceHit hit(String chunkId, long version, String text) {
        return new EvidenceHit(chunkId, version, "L1-L1", text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL);
    }

    private static EvidenceHit lineHit(String chunkId, long version, String text) {
        return new EvidenceHit(chunkId, version, "资费#L1-L1", text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL);
    }

    private static DocumentMetadata metadata(long version) {
        return new DocumentMetadata("doc-7", version, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), FROM, UNTIL);
    }

    private static List<EvidenceHit> search(InMemoryEvidenceIndex index) {
        return index.search(new EvidenceQuery(new EvidenceQuery.Request(
                "A 套餐多少钱？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, 10), Set.of("retail")));
    }

    private static final class RecordingWriter implements ChunkIndexWriter {
        final List<IndexedChunk> published = new ArrayList<>();
        final List<String> withdrawals = new ArrayList<>();

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            published.addAll(chunks);
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            throw new AssertionError("IngestService must publish a version atomically");
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            withdrawals.add(chunkId + "@" + documentVersion);
        }
    }
}
