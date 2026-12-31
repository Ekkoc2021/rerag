package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.retrieval.EmbeddingProvider;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.Reranker;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class MilvusFailoverTest {
    @Test
    void vectorSearchFailsOverWithScopeAndVersionButCreateNeverReplays() throws Exception {
        var a = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var b = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var failures = new AtomicInteger();
        var successful = new AtomicInteger();
        var sent = new AtomicReference<String>();
        a.createContext("/", exchange -> {
            failures.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        b.createContext("/", exchange -> {
            successful.incrementAndGet();
            sent.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = "{\"code\":0,\"data\":[{\"chunk\":\"guide:1\",\"rev\":3}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        a.start();
        b.start();
        try {
            String seeds = "http://127.0.0.1:" + a.getAddress().getPort()
                    + ",http://127.0.0.1:" + b.getAddress().getPort();
            var config = new ElasticsearchProperties("http://127.0.0.1:1", "docs", null, null, null, null, null);
            var epoch = mock(KnowledgeEpoch.class);
            when(epoch.current()).thenReturn(3L);
            var db = mock(JdbcTemplate.class);
            when(db.queryForList(anyString(), eq(String.class), eq(3L))).thenReturn(List.of("current"));
            var embedding = mock(EmbeddingProvider.class);
            when(embedding.embed(anyString())).thenReturn(new float[]{1f, 0f});
            ObjectProvider<Reranker> rerank = new ObjectProvider<>() {
                @Override public Reranker getIfAvailable() { return null; }
            };
            var index = mock(ElasticsearchEvidenceIndex.class);
            var query = new EvidenceQuery(new EvidenceQuery.Request("private question", Map.of(),
                    Instant.EPOCH, 2), Set.of("care"));
            var store = new MilvusStore(seeds, config, embedding, rerank, db, epoch, new ObjectMapper(), "");
            store.search(query, index);
            assertThat(sent.get()).contains("care", "current", "Strong").doesNotContain("private question");
            verify(index).hydrate(query, Map.of("guide:1", 3L));
            var publisher = new MilvusStore(seeds, config, embedding, rerank, db, epoch, new ObjectMapper(), "");
            assertThatThrownBy(publisher::publish).isInstanceOf(ResponseStatusException.class);
            assertThat(failures.get()).isEqualTo(2);
            assertThat(successful.get()).isOne();
        } finally {
            a.stop(0);
            b.stop(0);
        }
    }
}
