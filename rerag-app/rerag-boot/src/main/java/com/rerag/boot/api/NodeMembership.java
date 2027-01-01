package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Membership is for operators, never for leader election. Claims stay fenced in SQL. */
@Profile("lab")
@Component
@Order(7)
final class NodeMembership extends OncePerRequestFilter {
    private static final Set<String> INTERNAL = Set.of("/actuator/health", "/actuator/prometheus");
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("node-heartbeat").factory());
    private final String role;
    private final DrainPolicy drain = new DrainPolicy();

    @org.springframework.context.event.EventListener
    void readiness(org.springframework.boot.availability.AvailabilityChangeEvent<?> event) {
        if (event.getState() instanceof org.springframework.boot.availability.ReadinessState state)
            drain.ready(state == org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC);
    }

    @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    void beginShutdown() { drain.close(); }
    private final String node;
    private final JdbcTemplate db;
    private final MeterRegistry registry;

    NodeMembership(JdbcTemplate db, MeterRegistry registry, @Value("${rerag.role:combined}") String role,
                   @Value("${rerag.live.node:local}") String node) {
        if (!Set.of("api","worker","combined").contains(role) || !node.matches("[a-z0-9-]{1,32}"))
            throw new IllegalArgumentException("Invalid rerag role or node name");
        if (!role.equals("combined") && node.equals("local"))
            throw new IllegalArgumentException("Assign a unique rerag.live.node before splitting roles");
        this.role = role;
        this.node = node;
        this.db = db;
        this.registry = registry;
        db.execute("""
                create table if not exists rerag_node (
                  node text primary key, role text not null, seen timestamptz not null)
                """);
        db.execute("create index if not exists rerag_seen on rerag_node(seen)");
        heartbeat();
        ticker.scheduleWithFixedDelay(this::heartbeat, 8, 8, TimeUnit.SECONDS);
    }

    private void heartbeat() {
        try {
            db.update("""
                    insert into rerag_node(node,role,seen) values (?,?,now())
                    on conflict(node) do update set seen=now(),role=excluded.role
                    """, node, role);
            db.update("delete from rerag_node where seen < now()-interval '24 hours'");
        } catch (org.springframework.dao.DataAccessException failure) {
            registry.counter("rerag.node.missed").increment();
        }
    }

    @PreDestroy
    void stop() { ticker.shutdownNow(); }

    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (role.equals("worker") && !INTERNAL.contains(req.getRequestURI())) {
            res.setStatus(404);
            return;
        }
        res.setHeader("X-Rerag-Node", node);
        if (drain.rejects(req.getMethod(),req.getRequestURI())) {
            res.setStatus(503);
            res.setHeader("Retry-After","2");
            registry.counter("rerag.drain.rejected").increment();
            return;
        }
        chain.doFilter(req, res);
    }
}
