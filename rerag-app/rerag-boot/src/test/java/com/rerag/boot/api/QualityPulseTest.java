package com.rerag.boot.api;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class QualityPulseTest {
    @Test void correctRefusalsAndCacheHitsAreNotFailures() {
        assertFalse(new QualityPulse.Window(Instant.EPOCH,9,100,9,1,0,0,20000,4,1).alert());
        assertFalse(new QualityPulse.Window(Instant.EPOCH,10,100,10,0,0,0,15000,5,0).alert());
        assertTrue(new QualityPulse.Window(Instant.EPOCH,10,100,1,1,0,0,10,0,0).alert());
        assertTrue(new QualityPulse.Window(Instant.EPOCH,10,100,0,0,0,0,15001,0,0).alert());
        assertTrue(new QualityPulse.Window(Instant.EPOCH,1,0,0,0,1,0,1,0,0).alert());
        assertTrue(new QualityPulse.Window(Instant.EPOCH,0,1,0,0,0,1,1,0,0).alert());
        assertTrue(new QualityPulse.Window(Instant.EPOCH,0,0,0,0,0,0,0,5,1).alert());
    }
}
