package com.rerag.boot.api;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;

class ModelGateTest {
    @Test void overloadAndRecovery() {
        var gate = new ModelGate(4,0,0);
        assertTrue(gate.enter(false,null));
        gate.leave(false,true);
        assertEquals(2, gate.limit());
        for (int i=0;i<2;i++) {
            assertTrue(gate.enter(false,null));
            gate.leave(true,false);
        }
        assertEquals(3,gate.limit());
    }

    @Test void fullQueueRejectsAndInterruptDoesNotLeak() throws Exception {
        var gate = new ModelGate(1,1,3000);
        assertTrue(gate.enter(false,null));
        var pending = Thread.startVirtualThread(() -> assertThrows(CancellationException.class,
                () -> gate.enter(true,null)));
        try {
            for (int i=0; i<200 && gate.queued()==0; i++) Thread.sleep(5);
            assertEquals(1,gate.queued());
            assertFalse(gate.enter(false,null));
        } finally {
            pending.interrupt();
            pending.join(2000);
        }
        assertFalse(pending.isAlive());
        gate.leave(true,false);
        assertEquals(0,gate.queued());
        assertEquals(0,gate.active());
    }
}
