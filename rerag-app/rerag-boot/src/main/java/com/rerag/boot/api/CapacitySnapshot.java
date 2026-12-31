package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** No authorization decisions here. Exposed only through the existing OPERATE-only status route.
 * The heartbeat table belongs to a deployment. Meter counts belong to this JVM, never the fleet.
 */
@Component
@Profile("lab")
final class CapacitySnapshot {
    private final JdbcTemplate db;
    private final MeterRegistry registry;
    private final String node;

    CapacitySnapshot(JdbcTemplate db, MeterRegistry registry, @Value("${rerag.live.node:local}") String node) {
        this.db = db;
        this.registry = registry;
        this.node = node;
    }

    record Node(String node, String role, long ageSeconds, boolean fresh) {}
    record Fleet(long total, long fresh, List<Node> nodes) {}
    record Traffic(Long active, long served, long limited, long rejected, long error, Long meanMs) {}
    record Snapshot(Instant sampledAt, String node, Fleet fleet, Traffic json, Traffic sse,
                    Long modelActive, long modelRejected, long hotLocal, long hotShared,
                    long joined, long waitsExpired) {}

    Snapshot read() {
        var fleet = fleet();
        return new Snapshot(Instant.now(), node, fleet, traffic("json"), traffic("sse"),
                gauge("rerag.model.local.active"),
                counter("rerag.model.local.rejected") + counter("rerag.model.rejected"),
                cache("local_hit"), cache("redis_hit"), cache("join_peer") + cache("join_local"),
                cache("join_timeout"));
    }

    private Fleet fleet() {
        try {
            // Rolling upgrades and standalone deployments can lack a heartbeat table.
            if (!Boolean.TRUE.equals(db.queryForObject(
                    "select to_regclass('rerag_node') is not null", Boolean.class))) return null;
            return db.query("""
                    with nodes as (
                      select node, role, now()-seen as age from rerag_node
                    )
                    select node, role, floor(extract(epoch from age)) as seconds,
                           age <= interval '30 seconds' as fresh,
                           count(*) over () as total,
                           count(*) filter (where age <= interval '30 seconds') over () as recent
                    from nodes order by age, node limit 32
                    """, rs -> {
                var nodes = new java.util.ArrayList<Node>();
                long total = 0;
                long fresh = 0;
                while (rs.next()) {
                    total = rs.getLong("total");
                    fresh = rs.getLong("recent");
                    nodes.add(new Node(rs.getString("node"), rs.getString("role"),
                            Math.max(0, rs.getLong("seconds")), rs.getBoolean("fresh")));
                }
                return new Fleet(total, fresh, List.copyOf(nodes));
            });
        } catch (DataAccessException unavailable) {
            return null;
        }
    }

    private Traffic traffic(String lane) {
        var timers = registry.find("rerag.traffic.duration").tag("lane", lane).timers();
        double elapsed = 0;
        long served = 0, limited = 0, rejected = 0, error = 0;
        for (var timer : timers) {
            long count = timer.count();
            switch (timer.getId().getTag("result")) {
                case "served" -> served += count;
                case "limited" -> limited += count;
                case "rejected" -> rejected += count;
                case "error" -> error += count;
                case null, default -> { continue; }
            }
            elapsed += timer.totalTime(TimeUnit.MILLISECONDS);
        }
        long total = served + limited + rejected + error;
        return new Traffic(gauge("rerag.traffic.active", "lane", lane), served, limited, rejected, error,
                total == 0 ? null : Math.round(elapsed / total));
    }

    private Long gauge(String name, String... tags) {
        var gauge = registry.find(name).tags(tags).gauge();
        if (gauge == null) return null;
        double value = gauge.value();
        return Double.isFinite(value) ? Math.round(value) : null;
    }

    private long cache(String event) {
        return counter("rerag.hot.cache", "event", event);
    }

    private long counter(String name, String... tags) {
        return Math.round(registry.find(name).tags(tags).counters().stream()
                .mapToDouble(io.micrometer.core.instrument.Counter::count).sum());
    }
}
