package com.rerag.boot.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rerag.service.retrieval.StorageHttp;
import io.lettuce.core.cluster.SlotHash;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.mock.env.MockEnvironment;

class StorageTopologyTest {
    private static final String OPTIONS = "?targetServerType=primary&connectTimeout=2&socketTimeout=5&hostRecheckSeconds=1";

    @Test
    @EnabledIfEnvironmentVariable(named = "RERAG_TEST_STORE_PROFILE", matches = ".+")
    void clusterOverlayBindsDriverAndRedisRefreshOptions() throws Exception {
        var source = new FileSystemResource(System.getenv("RERAG_TEST_STORE_PROFILE"));
        var env = new MockEnvironment().withProperty("REDIS_SEEDS", "r1:6380,r2:6380,r3:6380")
                .withProperty("lab.redis.password", "test-only").withProperty("PG_SEEDS", "p1:5432,p2:5432")
                .withProperty("PG_DATABASE", "test").withProperty("PG_CA_PATH", "/run/pg-ca.crt");
        env.getPropertySources().addLast(new YamlPropertySourceLoader().load("cluster", source).getFirst());
        StorageTopology.validatePostgresUrl(env.getRequiredProperty("spring.datasource.url"));
        var config = Binder.get(env).bind("spring.data.redis", DataRedisProperties.class).get();
        assertThat(config.getCluster().getNodes()).containsExactly("r1:6380", "r2:6380", "r3:6380");
        assertThat(config.getLettuce().getCluster().getRefresh().getPeriod()).isEqualTo(Duration.ofSeconds(30));
        assertThat(env.getRequiredProperty("rerag.milvus-url")).isEqualTo("false");
    }

    @Test
    void pgJdbcRejectsSingleSeedDuplicateHostsReplicaPreferenceAndUnboundedSocket() {
        String url = "jdbc:postgresql://db-a:5432,db-b:5432/rerag" + OPTIONS;
        StorageTopology.validatePostgresUrl(url);
        for (String bad : List.of(url.replace(",db-b:5432", ""), url.replace("db-b", "db-a"),
                url.replace("primary", "preferSecondary"), url.replace("socketTimeout=5", "socketTimeout=0"))) {
            assertThatThrownBy(() -> StorageTopology.validatePostgresUrl(bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void missingOrFailedRedisReplicasBlockTheClusterRelease() {
        var topology = new LinkedHashMap<RedisClusterNode, Collection<RedisClusterNode>>();
        for (int i = 0; i < 3; i++) {
            var primary = mock(RedisClusterNode.class);
            var replica = mock(RedisClusterNode.class);
            when(primary.isConnected()).thenReturn(true);
            when(replica.isConnected()).thenReturn(true);
            topology.put(primary, List.of(replica));
        }
        StorageTopology.replicas(topology);
        var replica = topology.firstEntry().getValue().iterator().next();
        when(replica.isMarkedAsFail()).thenReturn(true);
        assertThatThrownBy(() -> StorageTopology.replicas(topology)).isInstanceOf(IllegalStateException.class);
        topology.pollFirstEntry();
        assertThatThrownBy(() -> StorageTopology.replicas(topology)).isInstanceOf(IllegalStateException.class);
        String prefix = "rerag:test:v61:1:{answer-digest}";
        assertThat(SlotHash.getSlot(prefix)).isEqualTo(SlotHash.getSlot(prefix + ":lease"));
    }

    /** Close the first connection before reading anything. The second seed is the real dev store. */
    @Test
    @EnabledIfEnvironmentVariable(named = "RERAG_TEST_STORE_HOST", matches = "[a-zA-Z0-9.-]+")
    void desktopReadOnlyFailoverWithOneBrokenEndpoint() throws Exception {
        String host = System.getenv("RERAG_TEST_STORE_HOST");
        Path secrets = Path.of(System.getenv("RERAG_TEST_STORE_SECRETS"));
        AtomicInteger terminated = new AtomicInteger();
        try (var broken = new ServerSocket()) {
            broken.bind(new InetSocketAddress("127.0.0.1", 0));
            String endpoint = "127.0.0.1:" + broken.getLocalPort();
            var worker = Thread.startVirtualThread(() -> {
                while (!broken.isClosed()) {
                    try (var socket = broken.accept()) {
                        terminated.incrementAndGet();
                    } catch (java.io.IOException done) {
                        return;
                    }
                }
            });
            try {
                String url = "jdbc:postgresql://" + endpoint + "," + host + ":15441/rerag_local" + OPTIONS;
                StorageTopology.validatePostgresUrl(url);
                var pg = new Properties();
                pg.setProperty("user", "rerag_dev");
                pg.setProperty("password", Files.readString(secrets.resolve("lab.pg.password")).strip());
                try (var connection = DriverManager.getConnection(url, pg)) {
                    connection.setReadOnly(true);
                    try (var query = connection.createStatement();
                         var row = query.executeQuery("select not pg_is_in_recovery(), 1")) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getBoolean(1)).isTrue();
                        assertThat(row.getInt(2)).isOne();
                    }
                }
                int afterPg = terminated.get();
                assertThat(afterPg).isPositive();
                String basic = "rerag_desktop:" + Files.readString(secrets.resolve("lab.es.password")).strip();
                String auth = "Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8));
                try (var store = new StorageHttp("http://" + endpoint + ",http://" + host + ":15444",
                        Duration.ofSeconds(2), auth)) {
                    var response = store.send("POST", "/rerag-local-evidence-v1/_search", "{\"size\":0}",
                            "application/json", Duration.ofSeconds(6), true);
                    assertThat(response.statusCode()).isEqualTo(200);
                    assertThat(response.body()).contains("\"failed\":0", "\"timed_out\":false");
                }
                assertThat(terminated.get()).isGreaterThan(afterPg);
            } finally {
                broken.close();
                worker.join(2000);
            }
        }
    }
}
