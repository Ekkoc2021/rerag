package com.rerag.service.retrieval.es;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.*;

class ParallelRecallTest {
    @Test void overlapAndSaturation() {
        var recall = new ParallelRecall(1,3000);
        var entered = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var pair = recall.run(() -> {
            assertTrue(await(entered));
            assertNull(recall.run(()->1,()->2).dense());
            done.countDown();
            return 1;
        }, () -> {
            entered.countDown();
            assertTrue(await(done));
            return 2;
        });
        assertEquals(new ParallelRecall.Pair<>(1,2),pair);
    }

    @Test void timeoutDoesNotLoseKeywordsOrSwallowMandatoryErrors() {
        var recall = new ParallelRecall(1,30);
        assertNull(recall.run(()->1,()-> await(new CountDownLatch(1)) ? 2 : 3).dense());
        assertThrows(IllegalArgumentException.class,()->recall.run(()->{throw new IllegalArgumentException();},()->2));
    }

    private boolean await(CountDownLatch latch) {
        try { return latch.await(2, TimeUnit.SECONDS); }
        catch (InterruptedException stop) { Thread.currentThread().interrupt(); return false; }
    }
}
