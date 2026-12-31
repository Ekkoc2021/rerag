package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Outer transport observations include authentication failures and queue time.
 * A committed 200 stream can still fail. Business outcomes are measured separately. */
@Component
@Profile("lab")
@Order(8)
final class TrafficMetrics extends OncePerRequestFilter {
    private final MeterRegistry meters;
    private final Map<String, AtomicInteger> active;

    TrafficMetrics(MeterRegistry meters) {
        this.meters = meters;
        active = Map.of("json", gauge("json"), "sse", gauge("sse"));
    }

    private AtomicInteger gauge(String lane) {
        return meters.gauge("rerag.traffic.active", java.util.List.of(
                io.micrometer.core.instrument.Tag.of("lane", lane)), new AtomicInteger());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        String lane = switch (req.getRequestURI()) {
            case "/api/v1/answers" -> "json";
            case "/api/v1/answers/stream" -> "sse";
            default -> null;
        };
        if (lane == null) {
            chain.doFilter(req, res);
            return;
        }
        AtomicInteger count = active.get(lane);
        var timer = Timer.start(meters);
        count.incrementAndGet();
        String result = "error";
        try {
            chain.doFilter(req, res);
            result = classify(res.getStatus());
        } finally {
            var completion = new Completion(count, lane, timer, result);
            try {
                if (req.isAsyncStarted()) req.getAsyncContext().addListener(completion);
                else completion.finish();
            } catch (IllegalStateException alreadyCompleted) {
                completion.finish();
            }
        }
    }

    private final class Completion implements AsyncListener {
        private final AtomicInteger count;
        private final String lane;
        private final Timer.Sample timer;
        private String result;

        Completion(AtomicInteger count, String lane, Timer.Sample timer, String result) {
            this.count = count;
            this.lane = lane;
            this.timer = timer;
            this.result = result;
        }

        public void onStartAsync(AsyncEvent e) { e.getAsyncContext().addListener(this); }
        public void onTimeout(AsyncEvent e) { failed(); }
        public void onError(AsyncEvent e) { failed(); }
        public void onComplete(AsyncEvent e) { finish(); }

        private synchronized void failed() {
            if (result != null) result = "error";
            finish();
        }

        synchronized void finish() {
            if (result == null) return;
            String outcome = result;
            result = null;
            count.decrementAndGet();
            timer.stop(Timer.builder("rerag.traffic.duration")
                    .tags("lane", lane, "result", outcome)
                    .serviceLevelObjectives(Duration.ofMillis(100), Duration.ofMillis(500),
                            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(10),
                            Duration.ofSeconds(30)).register(meters));
        }
    }

    static String classify(int status) {
        if (status == 429) return "limited";
        if (status >= 500) return "error";
        return status >= 400 ? "rejected" : "served";
    }
}
