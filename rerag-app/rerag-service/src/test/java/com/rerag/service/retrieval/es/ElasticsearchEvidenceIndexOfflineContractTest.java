package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceBackendContract;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Runs the shared backend contract offline against a stateful loopback fake Elasticsearch. */
class ElasticsearchEvidenceIndexOfflineContractTest extends EvidenceBackendContract {

    private StatefulFakeElasticsearchServer fake;
    private ElasticsearchEvidenceIndex index;

    @BeforeEach
    void setUp() throws IOException {
        fake = StatefulFakeElasticsearchServer.start();
        index = new ElasticsearchEvidenceIndex(new ElasticsearchProperties(
                fake.url(), null, null, null, null, null, null));
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    @Override
    protected EvidenceRetriever reader() {
        return index;
    }

    @Override
    protected ChunkIndexWriter writer() {
        return index;
    }
}
