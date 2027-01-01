package com.rerag.boot.api;

/** A late readiness event must never reopen an application that is already closing. */
final class DrainPolicy {
    private volatile boolean accepting = true;
    private boolean closing;

    synchronized void ready(boolean next) {
        accepting = !closing && next;
    }

    synchronized void close() {
        closing = true;
        accepting = false;
    }

    boolean rejects(String method, String path) {
        if (accepting || !method.equals("POST")) return false;
        return path.equals("/api/v1/answers") || path.equals("/api/v1/answers/stream")
                || path.startsWith("/api/v1/platform/jobs");
    }
}
