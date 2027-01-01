package com.rerag.service.retrieval.es;

import java.util.concurrent.*;
import java.util.function.Supplier;

/** Required lexical evidence is never replaced with an unrestricted search. */
final class ParallelRecall {
    record Pair<T>(T lexical, T dense) {}
    private final Semaphore slots;
    private final long timeout;

    ParallelRecall(int max, long millis) {
        if (max < 0 || max > 512 || millis < 1 || millis > 60000)
            throw new IllegalArgumentException("Invalid vector limits");
        slots = max == 0 ? null : new Semaphore(max);
        timeout = TimeUnit.MILLISECONDS.toNanos(millis);
    }

    <T> Pair<T> run(Supplier<T> required, Supplier<T> optional) {
        if (optional == null) return new Pair<>(required.get(),null);
        if (slots == null) return new Pair<>(required.get(),optional.get());
        if (!slots.tryAcquire()) return new Pair<>(required.get(),null);
        long start = System.nanoTime();
        var future = new FutureTask<T>(optional::get);
        try {
            Thread.startVirtualThread(() -> {
                try { future.run(); }
                finally { slots.release(); }
            });
        } catch (RuntimeException | Error unavailable) {
            slots.release();
            throw unavailable;
        }
        try {
            var lexical = required.get();
            try {
                return new Pair<>(lexical, future.get(Math.max(0,timeout-(System.nanoTime()-start)),TimeUnit.NANOSECONDS));
            } catch (TimeoutException late) {
                return new Pair<>(lexical,null);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof Error fatal) throw fatal;
                return new Pair<>(lexical,null);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Interrupted during recall");
            }
        } finally {
            future.cancel(true);
        }
    }
}
