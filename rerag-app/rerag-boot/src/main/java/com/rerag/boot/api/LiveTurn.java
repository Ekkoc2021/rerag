package com.rerag.boot.api;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

/** Request-local event sink. Never accepts model text. Only release() can publish answer data. */
final class LiveTurn implements AutoCloseable {
    enum Mode { FAST, DEEP, MAX }
    final Mode mode;
    final UUID id = UUID.randomUUID();
    final String actor;
    final StreamingChat provider;
    private final ObjectMapper json;
    private final OutputStream sink;
    private final long start = System.nanoTime();
    private long modelFirst = -1, firstDelta = -1, generationMs;
    private int input, output, reasoning, pieces, generationOutput;
    private boolean fallback, thought, committed, stopped, closed, repair, missingReceipt;
    private int generations;
    private LiveLeases leases;
    private LiveReceipts receipts;
    private String tenant;
    private long queueMs;
    private boolean reduced;
    private boolean routed;
    private final List<LiveReceipts.Entry> attempts = new ArrayList<>();
    private String stage = "";
    private java.util.List<String> decisions = java.util.List.of();

    synchronized void decisions(java.util.List<String> steps) {
        decisions = java.util.List.copyOf(steps);
    }
    private String verification = "NONE";
    private Thread heartbeat;
    private Runnable abortModel;
    private int events;

    LiveTurn(Mode mode, String actor, StreamingChat provider, ObjectMapper json, OutputStream sink) {
        this.mode = mode;
        this.actor = actor;
        this.provider = provider;
        this.json = json;
        this.sink = sink;
    }

    static LiveTurn current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                && attrs.getRequest().getAttribute(LiveTurn.class.getName()) instanceof LiveTurn turn) return turn;
        return null;
    }

    static void beforeCommit() {
        var turn = current();
        if (turn != null) turn.commit();
    }

    void register(String tenant, LiveLeases leases, LiveReceipts receipts) {
        this.tenant = tenant;
        this.leases = leases;
        this.receipts = receipts;
    }

    private Semaphore workers;

    void limit(Semaphore workers) { this.workers = workers; }

    static <T> T compute(Supplier<T> task) {
        var turn = current();
        return turn == null || turn.workers == null ? task.get() : turn.withPermit(task);
    }

    <T> T withPermit(Supplier<T> task) {
        long started = millis();
        try {
            if (!workers.tryAcquire(0, TimeUnit.MILLISECONDS)) {
                stage("queued");
                do {
                    check();
                    if (millis() - started >= 10000 || available() <= 0)
                        throw new org.springframework.web.server.ResponseStatusException(
                                org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
                } while (!workers.tryAcquire(200, TimeUnit.MILLISECONDS));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Shutdown");
        }
        try {
            synchronized (this) {
                check();
                queueMs = millis() - started;
            }
            return task.get();
        } finally {
            workers.release();
        }
    }

    synchronized void commit() {
        check();
        if (!committed && leases != null) leases.commit(id);
        committed = true;
    }

    synchronized void check() {
        if (stopped || closed) throw new CancellationException("Stream stopped");
    }

    synchronized boolean stopped() { return stopped; }

    synchronized boolean cancel() {
        if (committed || closed) return false;
        disconnect();
        return true;
    }

    private void disconnect() {
        stopped = true;
        if (abortModel != null) abortModel.run();
    }

    synchronized void onAbort(Runnable abort) {
        if (stopped || closed) {
            abort.run();
            check();
        }
        abortModel = abort;
    }

    synchronized void detach() { abortModel = null; }

    long millis() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }

    void start() {
        event("open", Map.of("id", id, "mode", mode));
        stage("context");
        heartbeat = Thread.startVirtualThread(() -> {
            try {
                while (true) {
                    Thread.sleep(750);
                    pulse();
                }
            } catch (InterruptedException done) {
                // Stream closed.
            } catch (RuntimeException lost) {
                cancel(); // Peer cancellation, disconnected client or failed lease renewal.
            }
        });
    }

    private synchronized void pulse() {
        if (closed || stopped || committed) return;
        if (leases != null) leases.renew(id);
        event("ping", Map.of("ms", millis()));
    }

    synchronized void stage(String next) {
        check();
        if (stage.equals(next)) return;
        stage = next;
        // Older clients reject unknown stage names. Detail may refine reflect, never publish.
        if (next.startsWith("audit")) {
            event("stage", Map.of("stage", "reflect", "detail", next, "ms", millis()));
        } else {
            event("stage", Map.of("stage", next, "ms", millis()));
        }
    }

    synchronized void usage(Integer in, Integer out) {
        if (in == null || out == null || in < 1 || out < 1) missingUsage();
        if (in != null) input += in;
        if (out != null) output += out;
    }

    synchronized void fallback() {
        check();
        fallback = true;
        stage("backup");
    }

    synchronized void routed() {
        check();
        routed = true;
    }

    synchronized void reduce() {
        reduced = true;
        stage("reduce");
    }

    synchronized boolean reduced() { return reduced; }

    long available() { return 27000 - (millis() - queueMs); }

    synchronized UUID beginAttempt(String route) {
        check();
        UUID key = UUID.randomUUID();
        if (receipts != null) receipts.open(key, id, tenant, leases.node, mode, route);
        return key;
    }

    void identify(UUID key, String model, String responseId) {
        if (receipts != null) receipts.identify(key, model, responseId);
    }

    // Planning and assessment are already counted via Observer.invoked. Persist only, never add twice.
    void finishAuxiliary(UUID key, LiveReceipts.Entry entry) {
        if (receipts != null) receipts.close(key, entry);
    }

    synchronized void finishAttempt(UUID key, LiveReceipts.Entry entry) {
        attempts.add(entry);
        if (!entry.complete()) missingUsage();
        if (entry.input() != null) input += entry.input();
        if (entry.output() != null) {
            output += entry.output();
            receipt(entry.output(), entry.reasoning() == null ? 0 : entry.reasoning(), entry.ms());
        }
        if (receipts != null) receipts.close(key, entry);
    }
    synchronized void missingUsage() { missingReceipt = true; }

    // LlmAnswerGenerator requests a second draft only after its deterministic checks fail.
    // Reuse the identical evidence, with tighter instructions and no second reasoning budget.
    synchronized Mode nextGeneration() {
        check();
        if (++generations == 1) return mode;
        repair = true;
        stage("repair");
        return Mode.FAST;
    }
    synchronized void verification(String code) { verification = code; }

    synchronized void piece(boolean thinking) {
        check();
        if (modelFirst < 0) modelFirst = millis();
        if (thinking) thought = true;
        pieces++;
        stage(thinking ? "thinking" : "draft");
    }

    synchronized void receipt(int tokens, int reasoningTokens, long ms) {
        if (reasoningTokens > 0) thought = true;
        generationMs += ms;
        generationOutput += tokens;
        reasoning += reasoningTokens;
    }

    record Stats(Mode mode, boolean thought, boolean fallback, long modelFirstMs, long firstDeltaMs,
                 long elapsedMs, int inputTokens, int outputTokens, int reasoningTokens,
                 int providerChunks, double tokensPerSecond, String verification, boolean repair, boolean missingReceipt,
                 long queueMs, boolean reduced, boolean routed, List<LiveReceipts.Entry> attempts) {}

    synchronized Stats stats() {
        double speed = generationMs == 0 ? 0 : Math.round(10000.0 * generationOutput / generationMs) / 10.0;
        return new Stats(mode, thought, fallback, modelFirst, firstDelta, millis(), input, output,
                reasoning, pieces, speed, verification, repair, missingReceipt,
                queueMs, reduced, routed, List.copyOf(attempts));
    }

    void release(AnswerResponse response) {
        try {
            release(response, ignored -> false, data -> {
                sink.write(data);
                sink.flush();
            });
        } catch (IOException gone) {
            disconnect();
            throw new CancellationException("Peer disconnected");
        }
    }

    @FunctionalInterface
    interface Publisher { void send(byte[] data) throws IOException; }

    void release(AnswerResponse response, java.util.function.Predicate<LivePublication> persist,
                 Publisher publisher) throws IOException {
        commit();
        if ("ANSWER_READY".equals(response.outcome())) {
            // commit() stops heartbeat emission, so the next id belongs to the publish marker.
            firstDelta = millis();
            var frames = LivePublication.verified(json, events + 2, response,
                    Map.of("answer", response, "stats", stats(), "steps", decisions));
            boolean resume = response.messageId() != null && persist.test(frames);
            event("stage", Map.of("stage", "publish", "ms", millis(), "resume", resume));
            publisher.send(frames.bytes());
            close();
            return;
        }
        synchronized (this) {
            event("final", Map.of("answer", response, "stats", stats(), "steps", decisions));
            close();
        }
    }

    void fault(int status) {
        try {
            event("fault", Map.of("status", status));
        } catch (CancellationException ignored) { /* client already gone */ }
    }

    private synchronized void event(String kind, Object data) {
        check();
        String frame = "id: " + (++events) + "\nevent: " + kind + "\ndata: "
                + json.writeValueAsString(data) + "\n\n";
        try {
            sink.write(frame.getBytes(StandardCharsets.UTF_8));
            sink.flush();
        } catch (IOException gone) {
            disconnect();
            throw new CancellationException("Peer disconnected");
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (heartbeat != null) heartbeat.interrupt();
    }
}
