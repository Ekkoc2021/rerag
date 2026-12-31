package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CapacitySnapshotTest {
    @Test void separatesLaneTotalsWeightsLatencyAndNeverInventsMissingGauges() {
        var meters = new SimpleMeterRegistry();
        try {
            var active = new AtomicInteger(3);
            meters.gauge("rerag.traffic.active", java.util.List.of(
                    io.micrometer.core.instrument.Tag.of("lane", "sse")), active);
            var served = meters.timer("rerag.traffic.duration", "lane", "sse", "result", "served");
            served.record(Duration.ofMillis(100));
            served.record(Duration.ofMillis(200));
            meters.timer("rerag.traffic.duration", "lane", "sse", "result", "limited")
                    .record(Duration.ofMillis(30));
            meters.timer("rerag.traffic.duration", "lane", "json", "result", "error")
                    .record(Duration.ofMillis(900));
            meters.counter("rerag.hot.cache", "event", "join_local").increment(4);
            meters.counter("rerag.hot.cache", "event", "join_peer").increment();
            meters.counter("rerag.model.rejected", "lane", "ONLINE").increment();
            meters.counter("rerag.model.local.rejected").increment(2);
            var snapshot = new CapacitySnapshot(mock(JdbcTemplate.class), meters, "app-a").read();
            assertThat(snapshot.node()).isEqualTo("app-a");
            assertThat(snapshot.fleet()).isNull();
            assertThat(snapshot.modelActive()).isNull();
            assertThat(snapshot.modelRejected()).isEqualTo(3);
            assertThat(snapshot.sse()).isEqualTo(new CapacitySnapshot.Traffic(3L, 2, 1, 0, 0, 110L));
            assertThat(snapshot.json()).isEqualTo(new CapacitySnapshot.Traffic(null, 0, 0, 0, 1, 900L));
            assertThat(snapshot.joined()).isEqualTo(5);
            assertThat(active.get()).isEqualTo(3);
        } finally {
            meters.close();
        }
    }
}
