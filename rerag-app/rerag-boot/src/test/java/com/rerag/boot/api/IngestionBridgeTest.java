package com.rerag.boot.api;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IngestionBridgeTest {
    @Test void onlyAcceptsCanonicalIdentifiers() {
        UUID id = UUID.randomUUID();
        assertEquals(id, IngestionBridge.parse(id.toString()));
        assertNull(IngestionBridge.parse(null));
        assertNull(IngestionBridge.parse("0000-0-0-0-1"));
        assertNull(IngestionBridge.parse("x".repeat(36)));
    }
}
