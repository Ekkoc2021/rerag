package com.rerag.boot.api;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The authenticated request computes the entire trusted result. Only immutable UTF-8
 * bytes cross the async boundary. No JDBC connection or model permit follows a slow client.
 */
final class LiveDelivery implements AsyncListener, WriteListener {
    private final Semaphore slots;
    private final AtomicBoolean released = new AtomicBoolean();
    private final AtomicBoolean ending = new AtomicBoolean();
    private AsyncContext context;
    private ServletOutputStream out;
    private byte[] data;
    private int offset;

    LiveDelivery(Semaphore slots) {
        this.slots = slots;
    }

    void send(HttpServletRequest request, HttpServletResponse response, byte[] data) throws IOException {
        this.data = data;
        out = response.getOutputStream();
        context = request.startAsync(request, response);
        try {
            context.setTimeout(5000);
            context.addListener(this);
            out.setWriteListener(this);
        } catch (RuntimeException failure) {
            finish();
            throw failure;
        }
    }

    void releaseIfSynchronous() {
        if (context == null) release();
    }

    @Override public void onWritePossible() throws IOException {
        // The container invokes us again when the socket has room. No polling or unbounded producer.
        while (!ending.get() && out.isReady()) {
            if (offset == data.length) {
                finish();
                return;
            }
            int count = Math.min(4096, data.length - offset);
            out.write(data, offset, count);
            offset += count;
        }
    }

    private void release() {
        if (released.compareAndSet(false, true)) slots.release();
    }

    private void finish() {
        if (ending.compareAndSet(false, true)) {
            try {
                context.complete();
            } catch (IllegalStateException closed) {
                // A concurrent completion or disconnect already ended the request.
            } finally {
                release();
            }
        }
    }

    @Override public void onTimeout(AsyncEvent event) { finish(); }
    @Override public void onError(AsyncEvent event) { finish(); }
    @Override public void onError(Throwable error) { finish(); }
    @Override public void onComplete(AsyncEvent event) { release(); }
    @Override public void onStartAsync(AsyncEvent event) {}
}
