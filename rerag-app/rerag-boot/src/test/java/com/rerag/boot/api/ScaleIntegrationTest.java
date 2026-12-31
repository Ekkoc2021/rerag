package com.rerag.boot.api;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ScaleIntegrationTest {
    @Test void misconfiguredCapacityFailsAtStartup() {
        assertThrows(IllegalArgumentException.class, () -> new TrafficLimits(1,3,4));
        assertThrows(IllegalArgumentException.class, () -> new TrafficLimits(0,7,1));
    }

    @Test void releasesPermitAfterFailureAndCancellation() {
        var pool = new Semaphore(1, true);
        var turn = new LiveTurn(LiveTurn.Mode.FAST, "operator", null,
                new ObjectMapper(), new ByteArrayOutputStream());
        turn.limit(pool);
        assertThrows(IllegalStateException.class, () -> turn.withPermit(() -> {
            assertEquals(0, pool.availablePermits());
            throw new IllegalStateException("unavailable");
        }));
        assertEquals(1, pool.availablePermits());
        assertTrue(turn.cancel());
        assertThrows(CancellationException.class, () -> turn.withPermit(() -> "unexpected"));
        assertEquals(1, pool.availablePermits());
    }

    @Test void doesNotAppendJsonToMetricsOrCommittedStreams() {
        var handler = new ApiExceptionHandler();
        var request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        var response = new MockHttpServletResponse();
        response.setContentType("application/openmetrics-text");
        var error = new IllegalStateException();
        var failure = handler.handleUnexpected(error, request, response);
        assertEquals(503, failure.getStatusCode().value());
        assertNull(failure.getBody());
        response.setCommitted(true);
        assertNull(handler.handleUnexpected(error, request, response));
    }
}
