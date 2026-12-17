package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.boot.api.DocumentCatalogService;
import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.persistence.JdbcDocumentCatalog;
import com.rerag.service.persistence.JdbcDocumentVersionStore;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.es.ElasticsearchClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Startup wiring for the Elasticsearch retrieval + JDBC persistence combination. The client is
 * constructed without network I/O and the index is ensured lazily, so the context starts against
 * an unreachable loopback URL.
 */
@SpringBootTest(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.retrieval.mode=elasticsearch",
        "rerag.elasticsearch.url=http://127.0.0.1:9",
        "rerag.document-api.enabled=true",
        "rerag.identity.users.alice=retail",
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "spring.datasource.url=jdbc:h2:mem:rerag_boot_es_jdbc"
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class ElasticsearchJdbcBootIntegrationTest {

    @MockitoBean
    private ChatModel chatModel;

    @Autowired
    private ApplicationContext context;

    @Test
    void startsWithElasticsearchAdaptersJdbcStoresAndSharedIngestionWiring() {
        assertThat(context.getBean(KnowledgeEpoch.class)).isNotNull();
        assertThat(context.getBean(AnswerCache.class)).isNotNull();
        assertThat(context.getBean(IngestService.class)).isNotNull();
        assertThat(context.getBeansOfType(KnowledgeEpoch.class)).hasSize(1);
        assertThat(context.getBeansOfType(AnswerCache.class)).hasSize(1);
        assertThat(context.getBeansOfType(IngestService.class)).hasSize(1);

        ChunkIndexWriter writer = context.getBean(ChunkIndexWriter.class);
        EvidenceRetriever retriever = context.getBean(EvidenceRetriever.class);
        Object writerSource = ((RetrievalSourceAware) writer).retrievalSource();
        Object retrieverSource = ((RetrievalSourceAware) retriever).retrievalSource();
        assertThat(writerSource).isInstanceOf(ElasticsearchClient.class)
                .isSameAs(retrieverSource);

        DocumentVersionStore versionStore = context.getBean(DocumentVersionStore.class);
        DocumentCatalog catalog = context.getBean(DocumentCatalog.class);
        assertThat(AopUtils.getTargetClass(versionStore))
                .isEqualTo(JdbcDocumentVersionStore.class);
        assertThat(AopUtils.getTargetClass(catalog)).isEqualTo(JdbcDocumentCatalog.class);

        assertThat(context.getBean(DocumentCatalogService.class)).isNotNull();
    }
}
