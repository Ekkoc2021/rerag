package com.rerag.boot.api;

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** JVM-local bulkhead. Aging bounds the lead an interactive call can gain over a worker. */
final class ModelGate {
    private record Waiter(long rank, long order) {}
    private final PriorityQueue<Waiter> queue = new PriorityQueue<>(
            Comparator.comparingLong(Waiter::rank).thenComparingLong(Waiter::order));
    private final int capacity;
    private final int backlog;
    private final long waitNanos;
    private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock(true);
    private final java.util.concurrent.locks.Condition changed = lock.newCondition();
    private volatile int limit;
    private volatile int active;
    private int successes;
    private long sequence;

    ModelGate(int capacity, int backlog, long waitMillis) {
        if (capacity < 1 || backlog < 0 || backlog > 4096 || waitMillis < 0 || waitMillis > 5000)
            throw new IllegalArgumentException("Invalid model gate");
        this.capacity = limit = capacity;
        this.backlog = backlog;
        this.waitNanos = TimeUnit.MILLISECONDS.toNanos(waitMillis);
    }

    int active() { return active; }
    int queued() {
        lock.lock();
        try { return queue.size(); } finally { lock.unlock(); }
    }
    int limit() { return limit; }

    boolean enter(boolean background, LiveTurn turn) {
        lock.lock();
        try { return enqueue(background,turn); } finally { lock.unlock(); }
    }

    private boolean enqueue(boolean background, LiveTurn turn) {
        if (queue.isEmpty() && active < limit) {
            active++;
            return true;
        }
        if (queue.size() >= backlog || waitNanos == 0) return false;
        long start = System.nanoTime();
        var waiter = new Waiter(start + (background ? waitNanos/3 : 0),sequence++);
        queue.add(waiter);
        try {
            for (;;) {
                long left = waitNanos - (System.nanoTime()-start);
                if (turn != null) {
                    turn.check();
                    left = Math.min(left, TimeUnit.MILLISECONDS.toNanos(turn.available()-500));
                }
                if (left <= 0) return false;
                if (queue.peek() == waiter && active < limit) {
                    active++;
                    return true;
                }
                changed.awaitNanos(Math.min(left,50_000_000));
            }
        } catch (InterruptedException cause) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Model wait interrupted");
        } finally {
            queue.remove(waiter);
            changed.signalAll();
        }
    }

    void leave(boolean ok, boolean congested) {
        lock.lock();
        try { adjust(ok,congested); } finally { lock.unlock(); }
    }

    private void adjust(boolean ok, boolean congested) {
        if (active <= 0) throw new IllegalStateException("Unbalanced gate release");
        active--;
        if (congested) {
            limit = Math.max(1,limit/2);
            successes = 0;
        } else if (ok && limit < capacity && ++successes >= limit) {
            limit++;
            successes = 0;
        }
        changed.signalAll();
    }
}
