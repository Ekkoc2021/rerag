package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class IngestServicePdfTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");
    private static final DocumentMetadata V1 = metadata(1);
    private static final DocumentMetadata V2 = metadata(2);
    private static final byte[] PDF = {'%', 'P', 'D', 'F', '-', 1, 2, 3, (byte) 0xFF};
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private static final KnowledgeSpaceSchemaRegistry REGISTRY =
            KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(Map.of(
                    "retail", new SpaceDefinition(
                            List.of("product", "region", "channel"),
                            List.of("product", "region", "channel")))));

    @Test
    void ingestPdfSendsExactBytesAndMapsPageAnchoredChunks() {
        String[] receivedName = new String[1];
        byte[][] receivedBytes = new byte[1][];
        ParserClient parser = pdfParser((documentId, filename, pdfContent) -> {
            assertThat(documentId).isEqualTo("doc-7");
            receivedName[0] = filename;
            receivedBytes[0] = pdfContent;
            return List.of(
                    new ParsedChunk("p1-1", "PARAGRAPH", List.of("Travel", "Hotels"),
                            "Q: Book?\nA: Yes.", "p1-L3-L4"),
                    new ParsedChunk("p1-2", "TABLE_ROW", List.of(),
                            "City: Berlin; Limit: 90", "p1-L5"));
        });
        RecordingWriter writer = new RecordingWriter();
        IngestService service = service(parser, writer, new InMemoryDocumentVersionStore());

        PublishResult result = service.ingestPdf(V1, "manual.PDF", PDF);

        assertThat(receivedName[0]).isEqualTo("manual.PDF");
        assertThat(receivedBytes[0]).isEqualTo(PDF);
        assertThat(result.changed()).isTrue();
        assertThat(result.chunkIds()).containsExactlyInAnyOrder("doc-7:p1-1", "doc-7:p1-2");
        assertThat(writer.published).containsExactly(
                new IndexedChunk(new EvidenceHit("doc-7:p1-1", 1, "Travel/Hotels#p1-L3-L4",
                        "Q: Book?\nA: Yes.",
                        Map.of("product", "A", "region", "GE", "channel", "shop"),
                        FROM, UNTIL, TrustLevel.OFFICIAL), "retail"),
                new IndexedChunk(new EvidenceHit("doc-7:p1-2", 1, "p1-L5",
                        "City: Berlin; Limit: 90",
                        Map.of("product", "A", "region", "GE", "channel", "shop"),
                        FROM, UNTIL, TrustLevel.OFFICIAL), "retail"));
        assertThat(epoch.current()).isEqualTo(1);
    }

    @Test
    void ingestPdfValidatesMetadataProductExtensionAndSizeBeforeCallingParser() {
        AtomicInteger parserCalls = new AtomicInteger();
        ParserClient parser = pdfParser((documentId, filename, pdfContent) -> {
            parserCalls.incrementAndGet();
            return List.of(chunk("c1", "正文"));
        });
        RecordingWriter writer = new RecordingWriter();
        IngestService service = service(parser, writer, new InMemoryDocumentVersionStore());
        DocumentMetadata noProduct = new DocumentMetadata("doc-7", 1, "retail",
                TrustLevel.OFFICIAL, Map.of("region", "GE", "channel", "shop"), FROM, UNTIL);

        assertThatThrownBy(() -> service.ingestPdf(null, "manual.pdf", PDF))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingestPdf(noProduct, "manual.pdf", PDF))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("product");
        assertThatThrownBy(() -> service.ingestPdf(V1, " ", PDF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, null, PDF))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.md", PDF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf.exe", PDF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "no-extension", PDF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf",
                new byte[2 * 1024 * 1024 + 1]))
                .isInstanceOf(IngestTooLargeException.class);

        assertThat(parserCalls).hasValue(0);
        assertThat(writer.published).isEmpty();
    }

    @Test
    void ingestPdfMapsUnsupportedParserToRetryableUnavailableError() {
        ParserClient textOnly = (documentId, filename, content) -> List.of(chunk("c1", "正文"));
        RecordingWriter writer = new RecordingWriter();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        IngestService service = service(textOnly, writer, store);

        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf", PDF))
                .isInstanceOf(ParserClientException.class)
                .satisfies(exception -> {
                    ParserClientException parserException = (ParserClientException) exception;
                    assertThat(parserException.getCode())
                            .isEqualTo(ParserClientException.ERROR_CODE_UNAVAILABLE);
                    assertThat(parserException.isRetryable()).isFalse();
                    assertThat(parserException.getCause())
                            .isInstanceOf(UnsupportedOperationException.class);
                });

        assertThat(writer.published).isEmpty();
        assertThat(store.chunkIds("doc-7", 1)).isEmpty();
    }

    @Test
    void ingestPdfAcceptsPdfExtensionCaseInsensitively() {
        AtomicInteger parserCalls = new AtomicInteger();
        ParserClient parser = pdfParser((documentId, filename, pdfContent) -> {
            parserCalls.incrementAndGet();
            return List.of(chunk("c1", "正文"));
        });
        IngestService service = service(parser, new RecordingWriter(),
                new InMemoryDocumentVersionStore());

        service.ingestPdf(V1, "MANUAL.PDF", PDF);
        service.ingestPdf(V1, "guide.Pdf", PDF);

        assertThat(parserCalls).hasValue(2);
    }

    @Test
    void ingestPdfRejectsInvalidChunksWithoutWriting() {
        RecordingWriter writer = new RecordingWriter();
        IngestService empty = service(pdfParser((documentId, filename, pdfContent) -> List.of()),
                writer, new InMemoryDocumentVersionStore());
        assertThatThrownBy(() -> empty.ingestPdf(V1, "manual.pdf", PDF))
                .isInstanceOf(IllegalArgumentException.class);

        IngestService duplicate = service(pdfParser((documentId, filename, pdfContent) -> List.of(
                new ParsedChunk("same", "PARAGRAPH", List.of(), "one", "p1-L1"),
                new ParsedChunk("same", "PARAGRAPH", List.of(), "two", "p1-L2"))),
                writer, new InMemoryDocumentVersionStore());
        assertThatThrownBy(() -> duplicate.ingestPdf(V1, "manual.pdf", PDF))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(writer.published).isEmpty();
        assertThat(writer.withdrawals).isEmpty();
    }

    @Test
    void ingestPdfSameVersionConflictStaleAndEpochRulesMatchTextIngest() {
        ParserClient parser = pdfParser((documentId, filename, pdfContent) ->
                List.of(chunk(pdfContent[0] == 1 ? "base-30" : "base-60",
                        pdfContent[0] == 1 ? "30 GEL" : "60 GEL")));
        RecordingWriter writer = new RecordingWriter();
        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        IngestService service = service(parser, writer, store);

        PublishResult first = service.ingestPdf(V1, "manual.pdf", new byte[] {1});
        PublishResult replay = service.ingestPdf(V1, "manual.pdf", new byte[] {1});
        assertThat(first.changed()).isTrue();
        assertThat(replay.changed()).isFalse();
        assertThat(epoch.current()).isEqualTo(1);

        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf", new byte[] {2}))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);
        // The first publish and its idempotent replay were recorded; the rejected conflict wrote
        // nothing further.
        assertThat(writer.published).hasSize(2);
        assertThat(store.chunkIds("doc-7", 1)).contains(Set.of("doc-7:base-30"));
        assertThat(epoch.current()).isEqualTo(1);

        PublishResult next = service.ingestPdf(V2, "manual.pdf", new byte[] {1});
        assertThat(next.changed()).isTrue();
        assertThat(epoch.current()).isEqualTo(2);

        assertThatThrownBy(() -> service.ingestPdf(V1, "manual.pdf", new byte[] {1}))
                .isInstanceOf(IngestException.class)
                .extracting(exception -> ((ReragException) exception).getCode())
                .isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);
    }

    private IngestService service(ParserClient parser, ChunkIndexWriter writer,
                                  DocumentVersionStore store) {
        return new IngestService(parser, writer, store, epoch, REGISTRY);
    }

    private static ParserClient pdfParser(PdfParse parser) {
        return new ParserClient() {
            @Override
            public List<ParsedChunk> parse(String documentId, String filename, String content) {
                throw new AssertionError("parse must not be called for PDF ingestion");
            }

            @Override
            public List<ParsedChunk> parsePdf(String documentId, String filename, byte[] content) {
                return parser.parse(documentId, filename, content);
            }
        };
    }

    @FunctionalInterface
    private interface PdfParse {
        List<ParsedChunk> parse(String documentId, String filename, byte[] pdfContent);
    }

    private static ParsedChunk chunk(String id, String text) {
        return new ParsedChunk(id, "PARAGRAPH", List.of(), text, "p1-L1");
    }

    private static DocumentMetadata metadata(long version) {
        return new DocumentMetadata("doc-7", version, "retail",
                TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), FROM, UNTIL);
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
