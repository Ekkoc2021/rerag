package com.rerag.boot.api;

import com.rerag.boot.iam.AccessRoutes;
import com.rerag.boot.iam.BrowserSessions;
import com.rerag.boot.iam.AccountService;
import com.rerag.boot.iam.TenantDirectory;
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
    @org.springframework.beans.factory.annotation.Autowired
    private BrowserSessions browsers;
    @org.springframework.beans.factory.annotation.Autowired
    private AccountService accounts;
    @org.springframework.beans.factory.annotation.Value("${rerag.live.enabled:false}")
    private boolean live;
    @org.springframework.beans.factory.annotation.Value("${rerag.identity.bootstrap-file:/run/secrets/lab.users}")
    private String bootstrapFile = "/run/secrets/lab.users";
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LiveQuota quota;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SharedAdmission admission;
    @org.springframework.beans.factory.annotation.Value("${rerag.telecom.url:}")
    private String telecomUrl = "";
    private final TenantDirectory directory;
    private final JdbcTemplate db;
    private final Map<String,Window> windows = new ConcurrentHashMap<>();
    private Semaphore capacity = new Semaphore(6);
    // Connection slots are bounded separately from active generation slots. A busy stream
    // must not prevent an operator from cancelling work or inspecting health.
    private Semaphore streams = new Semaphore(24);

    @org.springframework.beans.factory.annotation.Autowired
    void configureCapacity(TrafficLimits limits) {
        capacity = new Semaphore(limits.requests());
        streams = new Semaphore(limits.streams());
    }
    private record Window(long minute, int used) {}

    public LabAccess(TenantDirectory directory, JdbcTemplate db) {
        this.directory = directory;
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

    private static final Set<String> PUBLIC_ASSETS = Set.of(
            "/", "/index.html", "/mark.svg", "/workspace.js", "/live.js", "/workspace.css",
            "/account.html", "/account.js", "/account.css",
            "/lab.html", "/console.html", "/iam.html", "/iam.js", "/iam.css");

    private static final Set<String> SIGN_IN = Set.of(
            "GET /api/v1/auth/status", "POST /api/v1/auth/login", "POST /api/v1/auth/activate",
            "POST /api/v1/auth/logout", "POST /api/v1/auth/sso");

    // Vite fingerprints the public application bundle. Do not expose arbitrary paths or source maps.
    static boolean adminAsset(String path) {
        return path.equals("/admin/index.html")
                || path.matches("/admin/assets/[a-zA-Z0-9_-]+[.](js|css|svg)");
    }

    private boolean authenticate(TenantDirectory.Session session, String header) throws IOException {
        if (oidc != null) return oidc.matches(session.actor(), header);
        if (!session.bootstrap()) return directory.matchesLocal(session, header);
        Properties secrets = new Properties();
        try (var stream = Files.newInputStream(Path.of(bootstrapFile))) {
            secrets.load(stream);
        }
        return matches(secrets, session.actor(), header);
    }

    private int localLimit(String actor) {
        long now = Instant.now().getEpochSecond();
        long minute = now/60;
        var window = windows.compute(actor, (key, prev) ->
                new Window(minute,prev == null || prev.minute != minute ? 1 : prev.used+1));
        return window.used > 120 ? (int)(60 - now%60) : 0;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        try {
            dispatch(req,res,chain);
        } catch (RuntimeException | ServletException failure) {
            // Never append an error page to an open SSE stream or replay an ambiguous write.
            if (!live || res.isCommitted() || !databaseUnavailable(failure)) throw failure;
            res.reset();
            res.setStatus(503);
            res.setHeader("Cache-Control","no-store");
            res.setHeader("Retry-After","2");
        }
    }

    static boolean databaseUnavailable(Throwable cause) {
        for (int depth=0; cause != null && depth<16; depth++,cause=cause.getCause()) {
            if (cause instanceof org.springframework.jdbc.CannotGetJdbcConnectionException
                    || cause instanceof java.sql.SQLTransientConnectionException) return true;
            if (cause instanceof java.sql.SQLException sql && sql.getSQLState()!=null) {
                String state=sql.getSQLState();
                if (state.startsWith("08") || state.equals("57P01") || state.equals("57P02")
                        || state.equals("57P03")) return true;
            }
        }
        return false;
    }

    private void dispatch(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        String path = req.getRequestURI();
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Content-Security-Policy", "frame-ancestors 'self'; base-uri 'self'; object-src 'none'");
        if (path.equals("/actuator/health") || ((PUBLIC_ASSETS.contains(path) || adminAsset(path))
                && ("GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod())))) {
            chain.doFilter(req,res);
            return;
        }
        if (!path.matches("/[a-zA-Z0-9_./-]+") || path.contains("..") || path.contains("//")) {
            res.setStatus(400);
            return;
        }
        res.setHeader("Cache-Control", "no-store");
        String route = req.getMethod() + " " + path;
        if (SIGN_IN.contains(route) || route.equals("GET /api/v1/auth/callback")) {
            boolean callback = route.equals("GET /api/v1/auth/callback");
            if (!(callback ? BrowserSessions.transport(req) : BrowserSessions.sameOrigin(req))) {
                res.setStatus(403);
                return;
            }
            chain.doFilter(req, res);
            return;
        }
        String actor = req.getHeader("X-User-Id");
        String header = req.getHeader("Authorization");
        if (actor == null || !actor.matches("[a-zA-Z0-9_-]{1,64}")
                || Collections.list(req.getHeaders("Authorization")).size() > 1
                || Collections.list(req.getHeaders("X-User-Id")).size() != 1) {
            res.setStatus(401);
            return;
        }
        var session = directory.session(actor);
        // Only the administrator's setup-code endpoint also supports a directory API credential.
        if (header != null && path.startsWith("/api/v1/auth/") && !path.startsWith("/api/v1/auth/invite/")) {
            res.setStatus(403);
            return;
        }
        // Explicit API credentials never fall back to a browser cookie on failure.
        boolean valid;
        if (header == null) {
            valid = browsers != null && browsers.find(req, !path.equals("/api/v1/iam/me"))
                    .filter(id -> id.actor().equals(actor) && (oidc != null) == id.mode().equals("SSO")).isPresent();
        } else if (header.startsWith("Bearer ra_") && header.length() == 53) {
            valid = accounts.apiAccess(actor, header, route);
        } else {
            valid = authenticate(session, header);
        }
        if (!session.access().active() || !valid) {
            res.setStatus(401);
            return;
        }
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Rerag-Feedback", "37");
        if (live) {
            res.setHeader("X-Rerag-Live", "38");
            res.setHeader("X-Rerag-Receipts", "39");
            res.setHeader("X-Rerag-Reconciliation", "40");
        }
        if (!telecomUrl.isBlank() && session.access().spaces().contains("course"))
            res.setHeader("X-Rerag-Telecom", "1");
        directory.bind(req, session);
        long started = System.nanoTime();
        Semaphore slots = path.equals("/api/v1/answers/stream") ? streams : capacity;
        boolean permit = false;
        try {
            if (!AccessRoutes.allowed(session, req.getMethod(), path)) {
                res.setStatus(403);
                return;
            }
            boolean control = path.equals("/api/v1/answers/cancel");
            boolean answer = path.equals("/api/v1/answers") || path.equals("/api/v1/answers/stream");
            int retry = answer && admission != null ? admission.retryAfter(session.tenant(), actor)
                    : quota == null ? localLimit(actor) : quota.retryAfter(session.tenant(),actor,control);
            if (retry < 0) {
                res.setHeader("Retry-After","2");
                res.setStatus(503);
                return;
            }
            if (retry > 0 || (!control && !(permit = slots.tryAcquire()))) {
                res.setHeader("Retry-After", Integer.toString(Math.max(1,retry)));
                res.setStatus(429);
                return;
            }
            chain.doFilter(req,res);
        } finally {
            if (permit) slots.release();
            db.update("insert into lab_audit(actor,operation,status,ms) values (?,?,?,?)",
                    actor,req.getMethod()+" "+path,res.getStatus(),(System.nanoTime()-started)/1_000_000);
        }
    }
}
