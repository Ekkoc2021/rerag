package com.rerag.boot.api;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Cap actual bytes before the JDK string subscriber accumulates an unbounded body. */
final class BoundedChatBody implements HttpResponse.BodySubscriber<String> {
    private final HttpResponse.BodySubscriber<String> delegate =
            HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
    private Flow.Subscription subscription;
    private long remaining;
    private boolean failed;

    static HttpResponse.BodyHandler<String> handler() {
        return ignored -> new BoundedChatBody(2 * 1024 * 1024);
    }

    BoundedChatBody(long max) { remaining = max; }
    public CompletionStage<String> getBody() { return delegate.getBody(); }
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        delegate.onSubscribe(subscription);
    }

    public void onNext(List<ByteBuffer> buffers) {
        if (failed) return;
        for (var buffer : buffers) {
            remaining -= buffer.remaining();
            if (remaining < 0) {
                failed = true;
                subscription.cancel();
                delegate.onError(new IOException("Chat response too large"));
                return;
            }
        }
        delegate.onNext(buffers);
    }

    public void onError(Throwable error) { if (!failed) delegate.onError(error); }
    public void onComplete() { if (!failed) delegate.onComplete(); }
}
