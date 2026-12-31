package com.rerag.boot.api;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedAdmissionTest {
    @Test void validatesAndDoesNotFailOpen() {
        var meters = new SimpleMeterRegistry();
        var redis = mock(StringRedisTemplate.class, invocation -> {
            throw new org.springframework.dao.DataAccessResourceFailureException("offline");
        });
        assertThrows(IllegalArgumentException.class, () -> new SharedAdmission(redis, meters, "primary", 0,1,1,1));
        var gate = new SharedAdmission(redis, meters, "primary", 120, 20, 500, 80);
        assertEquals(-1, gate.retryAfter("tenant", "reader"));
        assertEquals(1, meters.get("rerag.admission.decisions").tag("outcome","unavailable").counter().count());
    }
}
