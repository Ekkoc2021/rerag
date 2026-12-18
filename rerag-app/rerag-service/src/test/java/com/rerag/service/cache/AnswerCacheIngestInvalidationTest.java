package com.rerag.service.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Ingestion and withdrawal must make answers cached before the change unservable. */
class AnswerCacheIngestInvalidationTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Instant FROM = NOW.minusSeconds(86_400);
    private static final Instant UNTIL = NOW.plusSeconds(86_400);
    private static final String PIPELINE = "pipeline-v1";
    private static final DocumentMetadata V1 = new DocumentMetadata("doc-7", 1, "retail",
            TrustLevel.OFFICIAL, Map.of("product", "A", "region", "GE", "channel", "shop"),
            FROM, UNTIL);

    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final InMemoryAnswerCache cache = new InMemoryAnswerCache(10, epoch,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
    private final IngestService ingestService = new IngestService(
            (documentId, filename, content) ->
                    List.of(new ParsedChunk("c1", "PARAGRAPH", List.of(), content, "L1-L1")),
            index, new InMemoryDocumentVersionStore(), epoch);

    @Test
    void publishingAChangedVersionBumpsTheEpochAndInvalidatesCachedAnswers() {
        CacheKey key = key(epoch.current());
        cache.put(key, answer(), Duration.ofHours(1));
        assertThat(cache.get(key)).isPresent();

        ingestService.ingest(V1, "manual.md", "30 GEL");

        assertThat(epoch.current()).isEqualTo(1);
        assertThat(cache.get(key)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void withdrawingBumpsTheEpochAndInvalidatesCachedAnswers() {
        ingestService.ingest(V1, "manual.md", "30 GEL");
        CacheKey key = key(epoch.current());
        cache.put(key, answer(), Duration.ofHours(1));
        assertThat(cache.get(key)).isPresent();

        ingestService.withdraw("doc-7", 1);

        assertThat(epoch.current()).isEqualTo(2);
        assertThat(cache.get(key)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void aWithdrawalThatFailsMidwayStillBumpsTheEpochAndInvalidatesCachedAnswers() {
        AtomicInteger withdrawals = new AtomicInteger();
        ChunkIndexWriter failingWriter = new ChunkIndexWriter() {
            @Override
            public UpsertOutcome upsert(IndexedChunk chunk) {
                return index.upsert(chunk);
            }

            @Override
            public void publishVersion(List<IndexedChunk> chunks) {
                index.publishVersion(chunks);
            }

            @Override
            public void withdraw(String chunkId, long documentVersion) {
                if (withdrawals.incrementAndGet() == 2) {
                    throw new IllegalStateException("withdraw failed midway");
                }
                index.withdraw(chunkId, documentVersion);
            }
        };
        IngestService service = new IngestService(
                (documentId, filename, content) -> List.of(
                        new ParsedChunk("c1", "PARAGRAPH", List.of(), content, "L1-L1"),
                        new ParsedChunk("c2", "PARAGRAPH", List.of(), content, "L2-L2")),
                failingWriter, new InMemoryDocumentVersionStore(), epoch);
        service.ingest(V1, "manual.md", "30 GEL");
        CacheKey key = key(epoch.current());
        cache.put(key, answer(), Duration.ofHours(1));

        assertThatThrownBy(() -> service.withdraw("doc-7", 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("withdraw failed midway");

        assertThat(epoch.current()).isEqualTo(2);
        assertThat(cache.get(key)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    private static CacheKey key(long epoch) {
        return CacheKey.from(new ReasoningRequest("A 套餐价格？",
                new RequestScope(Map.of("product", "A", "region", "GE", "channel", "shop"),
                        NOW, Set.of("retail"))), epoch, PIPELINE)
                .orElseThrow();
    }

    private static CachedAnswer answer() {
        return new CachedAnswer("价格是 30 GEL [1]。",
                List.of(new CachedAnswer.Citation("doc-7:c1", 1, "L1-L1", "30 GEL")), NOW);
    }
}
