package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.StorageHttp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StorageFailoverTest {
    private static final EvidenceQuery QUERY = new EvidenceQuery(
            new EvidenceQuery.Request("光猫 LOS 红灯", Map.of("region", "A"), Instant.EPOCH, 2), Set.of("care"));

    private static ElasticsearchProperties options(String url) {
        return new ElasticsearchProperties(url, "care", null, null, "test-only",
                Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    @Test
    void onlyAnApprovedPeerReceivesTheSameReadWithItsFilters() throws Exception {
        try (var bad = FakeElasticsearchServer.start(); var good = FakeElasticsearchServer.start()) {
            bad.respondWith(req -> new FakeElasticsearchServer.Response(503, "{}"));
            good.respondWith(req -> new FakeElasticsearchServer.Response(200, "{}"));
            String path = "/care/_search";
            var single = new ElasticsearchClient(options(bad.url()));
            assertThatThrownBy(() -> single.sendForJson("POST", path, "{}", "application/json", "read"))
                    .isInstanceOf(RetrievalUnavailableException.class);
            bad.clearRequests();
            var paired = new ElasticsearchClient(options(bad.url() + "," + good.url()));
            var payload = paired.writeJson(ElasticsearchQueryBuilder.searchRequest(QUERY).orElseThrow());
            paired.sendForJson("POST", path, payload, "application/json", "read");
            assertThat(bad.requests()).hasSize(1);
            assertThat(good.requests()).hasSize(1);
            assertThat(good.requests().getFirst().body()).isEqualTo(bad.requests().getFirst().body())
                    .contains("care", "region");
            assertThat(good.requests().getFirst().header("Authorization")).isEqualTo("ApiKey test-only");
            paired.sendForJson("POST", path, payload, "application/json", "read");
            paired.sendForJson("POST", path, payload, "application/json", "read");
            assertThat(bad.requests()).hasSize(1);
            assertThat(good.requests()).hasSize(3);
        }
    }

    @Test
    void noBulkReplayAndNoFailoverOnAuthorizationOrLoadShedding() throws Exception {
        try (var first = FakeElasticsearchServer.start(); var peer = FakeElasticsearchServer.start()) {
            for (int code : new int[]{401, 403, 429, 503}) {
                first.respondWith(req -> new FakeElasticsearchServer.Response(code, "{}"));
                var client = new ElasticsearchClient(options(first.url() + "," + peer.url()));
                var path = code == 503 ? "/care/_bulk" : "/care/_search";
                assertThat(client.sendRaw("POST", path, "{}", "application/json", "test").statusCode())
                        .isEqualTo(code);
            }
            assertThat(peer.requests()).isEmpty();
        }
    }

    @Test
    void partialSearchWithHttp200CannotBecomeAnAnswer() throws Exception {
        try (var node = FakeElasticsearchServer.start()) {
            var index = new ElasticsearchEvidenceIndex(options(node.url()));
            for (String response : new String[]{"{\"timed_out\":true}", "{\"_shards\":{\"failed\":1}}"}) {
                node.respondWith(req -> new FakeElasticsearchServer.Response(200, response));
                assertThatThrownBy(() -> index.search(QUERY))
                        .isInstanceOf(RetrievalUnavailableException.class).hasMessageContaining("Incomplete");
            }
        }
    }

    @Test
    void rejectMixedSchemesCredentialsAndCrossClusterSeeds() throws Exception {
        for (String bad : new String[]{"https://a,http://b", "https://user:pwd@a", "http://a?q=x", "http://a,"}) {
            assertThatThrownBy(() -> StorageHttp.endpoints(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        try (var a = FakeElasticsearchServer.start(); var b = FakeElasticsearchServer.start()) {
            a.respondWith(req -> new FakeElasticsearchServer.Response(200, req.path().equals("/")
                    ? "{\"cluster_uuid\":\"one\"}" : """
                    {"status":"green","number_of_data_nodes":2,"active_primary_shards":2,"active_shards":4}
                    """));
            b.respondWith(req -> new FakeElasticsearchServer.Response(200, "{\"cluster_uuid\":\"two\"}"));
            var config = options(a.url() + "," + b.url());
            assertThatThrownBy(() -> ElasticsearchClient.verifyCluster(config, "one"))
                    .isInstanceOf(IllegalStateException.class);
            b.respondWith(req -> new FakeElasticsearchServer.Response(200, "{\"cluster_uuid\":\"one\"}"));
            ElasticsearchClient.verifyCluster(config, "one");
        }
    }
}
