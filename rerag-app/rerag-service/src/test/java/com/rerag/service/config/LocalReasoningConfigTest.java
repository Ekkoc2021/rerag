package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClientException;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LocalReasoningConfigTest {

    @Test
    void memoryModeRegistersTheAdapterGroupAndValidatesTheSharedSource() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        IngestionWiringAutoConfiguration.class))
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                    assertThat(context).hasSingleBean(DocumentVersionStore.class);
                    assertThat(context).hasSingleBean(IngestService.class);
                    assertThat(context).hasSingleBean(KnowledgeEpoch.class);
                    assertThat(context).hasSingleBean(AnswerCache.class);
                    assertThat(context).hasSingleBean(TraceStore.class);
                });
    }

    @Test
    void withoutTheModeTheMemoryAdaptersAreNotRegistered() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        IngestionWiringAutoConfiguration.class))
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ChunkIndexWriter.class);
                    assertThat(context).doesNotHaveBean(EvidenceRetriever.class);
                    assertThat(context).doesNotHaveBean(DocumentVersionStore.class);
                    assertThat(context).doesNotHaveBean(IngestService.class);
                    assertThat(context).hasSingleBean(KnowledgeEpoch.class);
                    assertThat(context).hasSingleBean(AnswerCache.class);
                    assertThat(context).doesNotHaveBean(TraceStore.class);
                });
    }

    @Test
    void unconfiguredParserReportsUnavailableForTextAndPdfIngest() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        IngestionWiringAutoConfiguration.class))
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .run(context -> {
                    IngestService ingestService = context.getBean(IngestService.class);
                    DocumentMetadata metadata = new DocumentMetadata("doc-7", 1, "retail",
                            TrustLevel.OFFICIAL,
                            Map.of("product", "A", "region", "GE", "channel", "shop"),
                            null, null);

                    assertThatThrownBy(() -> ingestService.ingest(metadata, "manual.md", "正文"))
                            .isInstanceOf(ParserClientException.class)
                            .hasMessageContaining("not configured")
                            .satisfies(exception -> assertThat(
                                    ((ParserClientException) exception).getCode())
                                    .isEqualTo(ParserClientException.ERROR_CODE_UNAVAILABLE));
                    assertThatThrownBy(() -> ingestService.ingestPdf(metadata, "manual.pdf",
                            new byte[] {1}))
                            .isInstanceOf(ParserClientException.class)
                            .hasMessageContaining("not configured")
                            .satisfies(exception -> assertThat(
                                    ((ParserClientException) exception).getCode())
                                    .isEqualTo(ParserClientException.ERROR_CODE_UNAVAILABLE));
                });
    }

    @Test
    void overridingOnlyTheRetrieverIsRejectedAsASplitSource() {
        Object otherSource = new Object();

        new ApplicationContextRunner()
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .withBean(EvidenceRetriever.class, () -> new SourceAwareRetriever(otherSource))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("same retrieval source");
                });
    }

    @Test
    void aWriterWithoutARetrieverIsRejected() {
        Object source = new Object();

        new ApplicationContextRunner()
                .withUserConfiguration(RetrievalConsistencyConfig.class)
                .withBean(ChunkIndexWriter.class, () -> new SourceAwareWriter(source))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("must be provided together");
                });
    }

    @Test
    void portsWithDifferentSourcesAreRejected() {
        new ApplicationContextRunner()
                .withUserConfiguration(RetrievalConsistencyConfig.class)
                .withBean(ChunkIndexWriter.class, () -> new SourceAwareWriter(new Object()))
                .withBean(EvidenceRetriever.class, () -> new SourceAwareRetriever(new Object()))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("same retrieval source");
                });
    }

    @Test
    void portsWithTheSameSourceAreAccepted() {
        Object source = new Object();

        new ApplicationContextRunner()
                .withUserConfiguration(RetrievalConsistencyConfig.class)
                .withBean(ChunkIndexWriter.class, () -> new SourceAwareWriter(source))
                .withBean(EvidenceRetriever.class, () -> new SourceAwareRetriever(source))
                .run(context -> assertThat(context).hasNotFailed());
    }

    private static final class SourceAwareWriter implements ChunkIndexWriter, RetrievalSourceAware {

        private final Object source;

        private SourceAwareWriter(Object source) {
            this.source = source;
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            throw new UnsupportedOperationException("test writer");
        }

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            throw new UnsupportedOperationException("test writer");
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            throw new UnsupportedOperationException("test writer");
        }

        @Override
        public Object retrievalSource() {
            return source;
        }
    }

    private static final class SourceAwareRetriever implements EvidenceRetriever, RetrievalSourceAware {

        private final Object source;

        private SourceAwareRetriever(Object source) {
            this.source = source;
        }

        @Override
        public List<EvidenceHit> search(EvidenceQuery query) {
            throw new UnsupportedOperationException("test retriever");
        }

        @Override
        public Object retrievalSource() {
            return source;
        }
    }
}
