package com.rerag.boot.api;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Identity and authorization are isolated per deployment. No credentials in URLs. */
@Component
@Profile("lab")
@Order(10)
public final class LabAccess extends OncePerRequestFilter {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private EnterpriseIdentity oidc;
    private final UserGrantResolver grants;
    private final JdbcTemplate db;
    private final Map<String,Window> windows = new ConcurrentHashMap<>();
    private final Semaphore capacity = new Semaphore(6);
    private record Window(long minute, int used) {}

    public LabAccess(UserGrantResolver grants, JdbcTemplate db) {
        this.grants = grants;
        this.db = db;
        db.execute("""
            create table if not exists lab_audit (
              id bigserial primary key, created timestamptz default now(),
              actor text not null, operation text not null, status int not null, ms bigint not null)
            """);
    }

    static boolean matches(Properties secrets, String actor, String header) {
        if (actor == null || header == null || !actor.matches("[a-zA-Z0-9_-]{1,64}")) return false;
        String expected = secrets.getProperty(actor);
        return expected != null && expected.length() >= 32 && MessageDigest.isEqual(
                ("Bearer " + expected).getBytes(StandardCharsets.UTF_8),
                header.getBytes(StandardCharsets.UTF_8));
    }

    static boolean allowed(String actor, String method, String path) {
        if (path.startsWith("/actuator/")) return method.equals("GET") && actor.equals("curator")
                && path.equals("/actuator/prometheus");
        if (path.startsWith("/api/v1/platform/")) {
            return actor.equals("curator") && (method.equals("POST") || method.equals("GET"));
        }
        if (method.equals("GET")) {
            if (path.equals("/api/v1/lab/audit")) return actor.equals("auditor");
            if (path.startsWith("/api/v1/lab/submissions")) return actor.equals("approver");
            return !actor.equals("auditor");
        }
        if (method.equals("DELETE")) return actor.equals("curator")
                || (actor.equals("approver") && path.startsWith("/api/v1/documents/sandbox-"));
        if (!method.equals("POST")) return false;
        if (path.equals("/api/v1/lab/submissions")) return actor.equals("editor");
        if (path.startsWith("/api/v1/lab/submissions/")) return actor.equals("approver");
        if (path.startsWith("/api/v1/knowledge-bases/")) return actor.equals("curator");
        return !actor.equals("auditor") && (path.equals("/api/v1/answers")
                || path.startsWith("/api/v1/answers/") || path.startsWith("/api/v1/conversations")
                || Set.of("/api/v1/lab/feedback","/api/v1/lab/rank","/api/v1/lab/experiment","/api/v1/lab/diagnose").contains(path));
    }

    private static final Set<String> PUBLIC_ASSETS = Set.of(
            "/", "/index.html", "/mark.svg", "/workspace.js", "/workspace.css",
            "/lab.html", "/console.html");

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        String path = req.getRequestURI();
        if (path.equals("/actuator/health") || (PUBLIC_ASSETS.contains(path)
                && ("GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod())))) {
            chain.doFilter(req,res);
            return;
        }
        if (!path.matches("/[a-zA-Z0-9_./-]+") || path.contains("..") || path.contains("//")) {
            res.setStatus(400);
            return;
        }
        String actor = req.getHeader("X-User-Id");
        String header = req.getHeader("Authorization");
        boolean authenticated;
        if (oidc != null) {
            authenticated = oidc.matches(actor,header);
        } else {
            Properties secrets = new Properties();
            try (var stream = Files.newInputStream(Path.of("/run/secrets/lab.users"))) {
                secrets.load(stream);
            }
            authenticated = matches(secrets,actor,header);
        }
        if (!authenticated || Collections.list(req.getHeaders("Authorization")).size()!=1
                || Collections.list(req.getHeaders("X-User-Id")).size() != 1
                || grants.resolve(actor).isEmpty()) {
            res.setStatus(401);
            return;
        }
        long started = System.nanoTime();
        boolean permit = false;
        try {
            if (!allowed(actor,req.getMethod(),path)) {
                res.setStatus(403);
                return;
            }
            long minute = Instant.now().getEpochSecond()/60;
            var w = windows.compute(actor, (key, prev) ->
                    new Window(minute,prev == null || prev.minute != minute ? 1 : prev.used+1));
            if (w.used > 120 || !(permit = capacity.tryAcquire())) {
                res.setStatus(429);
                return;
            }
            chain.doFilter(req,res);
        } finally {
            if (permit) capacity.release();
            db.update("insert into lab_audit(actor,operation,status,ms) values (?,?,?,?)",
                    actor,req.getMethod()+" "+path,res.getStatus(),(System.nanoTime()-started)/1_000_000);
        }
    }
}
