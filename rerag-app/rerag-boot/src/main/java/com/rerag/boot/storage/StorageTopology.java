package com.rerag.boot.storage;

import com.rerag.service.retrieval.StorageHttp;
import com.rerag.service.retrieval.es.ElasticsearchClient;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import io.lettuce.core.cluster.SlotHash;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Opt-in release gate for the clustered deployment profile. Never run this as a
 * liveness check: losing a replica must not restart healthy serving applications.
 */
@Component
@ConditionalOnProperty(name = "rerag.storage.require-cluster", havingValue = "true")
final class StorageTopology implements SmartInitializingSingleton {
    private final JdbcTemplate db;
    private final RedisConnectionFactory redis;
    private final ElasticsearchProperties elastic;
    private final String clusterId;

    StorageTopology(@Value("${spring.datasource.url}") String url, JdbcTemplate db,
                    RedisConnectionFactory redis, ElasticsearchProperties elastic,
                    @Value("${rerag.storage.elasticsearch-uuid}") String clusterId,
                    @Value("${rerag.milvus-url:false}") String milvus,
                    @Value("${rerag.milvus-token:}") String milvusToken) {
        validatePostgresUrl(url);
        requireHttps(elastic.url());
        if (!"false".equalsIgnoreCase(milvus)) {
            requireHttps(milvus);
            if (milvusToken.isBlank()) throw new IllegalArgumentException("Provide the Milvus service credential");
        }
        this.db = db;
        this.redis = redis;
        this.elastic = elastic;
        this.clusterId = clusterId;
    }

    private static void requireHttps(String seeds) {
        if (StorageHttp.endpoints(seeds).stream().anyMatch(url -> !url.startsWith("https://")))
            throw new IllegalArgumentException("Use HTTPS endpoints in the cluster profile");
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                select not pg_is_in_recovery() and current_setting('transaction_read_only') = 'off'
                    and exists (select 1 from pg_stat_replication where state = 'streaming')
                """, Boolean.class))) {
            throw new IllegalStateException("PostgreSQL requires a writable primary and streaming standby");
        }
        try (var connection = redis.getClusterConnection()) {
            var cluster = connection.clusterCommands();
            var info = cluster.clusterGetClusterInfo();
            if (!"ok".equals(info.getState()) || !Long.valueOf(SlotHash.SLOT_COUNT).equals(info.getSlotsOk()))
                throw new IllegalStateException("Redis cluster does not have all slots online");
            replicas(cluster.clusterGetMasterReplicaMap());
        }
        ElasticsearchClient.verifyCluster(elastic, clusterId);
    }

    static void validatePostgresUrl(String url) {
        if (!url.startsWith("jdbc:postgresql://"))
            throw new IllegalArgumentException("Cluster mode requires PostgreSQL");
        try {
            var driver = DriverManager.getDriver(url);
            var options = new Properties();
            for (var info : driver.getPropertyInfo(url, new Properties())) {
                if (info.value != null) options.setProperty(info.name, info.value);
            }
            var hosts = options.getProperty("PGHOST", "").split(",");
            var ports = options.getProperty("PGPORT", "").split(",");
            var endpoints = new HashSet<String>();
            if (ports.length == hosts.length) {
                for (int i = 0; i < hosts.length; i++) endpoints.add(hosts[i] + ":" + ports[i]);
            }
            if (endpoints.size() < 2 || !"primary".equals(options.getProperty("targetServerType"))
                    || Integer.parseInt(options.getProperty("connectTimeout", "0")) <= 0
                    || Integer.parseInt(options.getProperty("socketTimeout", "0")) <= 0)
                throw new IllegalArgumentException("Require distinct PG endpoints, targetServerType=primary and timeouts");
        } catch (SQLException | NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid clustered PostgreSQL configuration");
        }
    }

    static void replicas(Map<RedisClusterNode, Collection<RedisClusterNode>> nodes) {
        if (nodes.size() < 3) throw new IllegalStateException("Redis cluster needs three primaries");
        for (var node : nodes.entrySet()) {
            if (!healthy(node.getKey()) || node.getValue().stream().noneMatch(StorageTopology::healthy))
                throw new IllegalStateException("Each Redis primary requires a healthy replica");
        }
    }

    private static boolean healthy(RedisClusterNode node) {
        return node.isConnected() && !node.isMarkedAsFail();
    }
}
