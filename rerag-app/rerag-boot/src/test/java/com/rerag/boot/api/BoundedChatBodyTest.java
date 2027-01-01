package com.rerag.boot.api;

import java.util.List;
import java.nio.ByteBuffer;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BoundedChatBodyTest {
    @Test void refuseChunkedOverflow() {
        var subscription = mock(Flow.Subscription.class);
        var body = new BoundedChatBody(4);
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.allocate(2)));
        body.onNext(List.of(ByteBuffer.allocate(3)));
        verify(subscription).cancel();
        assertThrows(CompletionException.class,()->body.getBody().toCompletableFuture().join());
        var ok = new BoundedChatBody(4);
        ok.onSubscribe(mock(Flow.Subscription.class));
        ok.onNext(List.of(ByteBuffer.allocate(4)));
        ok.onComplete();
        assertEquals(4,ok.getBody().toCompletableFuture().join().length());
        assertTrue(JvmSample.now().platformThreads()>0);
    }
}
