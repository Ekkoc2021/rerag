package com.rerag.boot.api;

import java.time.Duration;
import java.util.function.LongSupplier;

/** Tickets fence late completions from a previous generation. Only one probe may leave HALF_OPEN. */
final class ModelCircuit {
    private final LongSupplier clock;
    private final long cooldown;
    private long generation;
    private int failures;
    private long retryAt;
    private State state = State.CLOSED;

    enum State { CLOSED, OPEN, HALF_OPEN }

    ModelCircuit(LongSupplier clock, Duration cooldown) {
        this.clock = clock;
        this.cooldown = cooldown.toNanos();
    }

    synchronized State state() { return state; }

    synchronized long acquire() {
        if (state == State.CLOSED) return generation;
        if (state == State.HALF_OPEN || clock.getAsLong() - retryAt < 0) return -1;
        state = State.HALF_OPEN;
        return generation;
    }

    // Admission refusal says nothing about provider health. Give a skipped half-open probe back.
    synchronized void abandon(long ticket) {
        if (ticket == generation && state == State.HALF_OPEN) {
            generation++;
            state = State.OPEN;
        }
    }

    synchronized void finish(long ticket, boolean success) {
        if (ticket < 0 || ticket != generation) return;
        if (success) {
            failures = 0;
            if (state == State.HALF_OPEN) generation++;
            state = State.CLOSED;
        } else if (state == State.HALF_OPEN || ++failures >= 4) {
            generation++;
            state = State.OPEN;
            retryAt = clock.getAsLong() + cooldown;
            failures = 0;
        }
    }
}
