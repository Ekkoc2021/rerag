package com.rerag.boot.api;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class TrafficMetricsTest {
    @Test void disconnectReleasesGaugeWithoutCountingSuccess() {
        var registry = new SimpleMeterRegistry();
        try {
            var filter = new TrafficMetrics(registry);
            var req = new MockHttpServletRequest("POST", "/api/v1/answers/stream");
            var gauge = registry.get("rerag.traffic.active").tag("lane","sse").gauge();
            assertThrows(IOException.class, () -> filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> {
                assertEquals(1, gauge.value());
                throw new IOException("disconnect");
            }));
            assertEquals(0, gauge.value());
            assertEquals(1, registry.get("rerag.traffic.duration").tag("result","error").timer().count());
            assertEquals("limited", TrafficMetrics.classify(429));
            assertEquals("rejected", TrafficMetrics.classify(403));
            assertEquals("error", TrafficMetrics.classify(503));
        } finally {
            registry.close();
        }
    }
}
