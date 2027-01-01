package com.rerag.boot.iam;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Only opaque, random secrets travel in cookies. Keep the session directory shared across instances. */
@Service
@Profile("lab")
public final class BrowserSessions {
    private static final Duration LIFETIME = Duration.ofHours(8);
    private static final String LIVE = "expires > now() and seen > now() - interval '30 minutes'";
    private final JdbcTemplate db;
    private final TenantDirectory directory;

    public BrowserSessions(JdbcTemplate db, TenantDirectory directory) {
        this.db = db;
        this.directory = directory;
    }

    public record Identity(UUID id, String actor, String mode) {}
    public record Device(UUID id, String actor, String mode, String device,
                         Instant created, Instant seen, Instant expires, boolean current) {}

    // Reject browser credentials on plaintext LAN requests. HTTPS termination must be trusted by the container.
    public static boolean transport(HttpServletRequest req) {
        return req.isSecure() || (isLoopback(req.getRemoteAddr()) && isLoopback(req.getServerName()));
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "::1".equals(host) || "[::1]".equals(host) || "0:0:0:0:0:0:0:1".equals(host);
    }

    public static boolean sameOrigin(HttpServletRequest req) {
        String site = req.getHeader("Sec-Fetch-Site");
        String origin = req.getHeader("Origin");
        String expected = req.getScheme() + "://" + req.getHeader("Host");
        return transport(req) && "1".equals(req.getHeader("X-Rerag-Browser"))
                && (site == null || "same-origin".equals(site))
                && (origin == null || expected.equalsIgnoreCase(origin));
    }

    static String cookie(HttpServletRequest req, String key) {
        if (req.getCookies() == null) return null;
        String value = null;
        for (Cookie item : req.getCookies()) {
            if (!item.getName().equals(name(req, key))) continue;
            if (value != null || !item.getValue().matches("[A-Za-z0-9_-]{43}")) return null;
            value = item.getValue();
        }
        return value;
    }

    private static String name(HttpServletRequest req, String key) {
        return (req.isSecure() ? "__Secure-" : "") + "rerag_" + key + "_" + req.getServerPort();
    }

    static void setCookie(HttpServletRequest req, HttpServletResponse res, String key, String value, Duration age) {
        res.addHeader("Set-Cookie", ResponseCookie.from(name(req, key), value)
                .path("/api/v1/").httpOnly(true).secure(req.isSecure()).sameSite("Lax").maxAge(age)
                .build().toString());
    }

    public Optional<Identity> find(HttpServletRequest req, boolean touch) {
        String value = cookie(req, "session");
        if (value == null || !sameOrigin(req)) return Optional.empty();
        var result = db.query("select id, actor, mode from iam_browser where digest=? and " + LIVE,
                (rs,n) -> new Identity(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                LocalTokens.digest(value)).stream().findFirst();
        if (touch) result.ifPresent(id -> db.update("""
                update iam_browser set seen=clock_timestamp() where id=?
                and seen < now() - interval '1 minute' and
                """ + LIVE, id.id()));
        return result;
    }

    void create(HttpServletRequest req, HttpServletResponse res, String actor, String mode, Instant ceiling) {
        String secret = LocalTokens.generate();
        String device = Optional.ofNullable(req.getHeader("User-Agent")).orElse("Unknown");
        var lifetime = ceiling == null ? LIFETIME : Duration.between(Instant.now(), ceiling);
        if (lifetime.compareTo(LIFETIME) > 0) lifetime = LIFETIME;
        if (lifetime.toSeconds() <= 0) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        clear(req);
        db.update("delete from iam_browser where not (" + LIVE + ")");
        db.update("""
                delete from iam_browser where id in (
                  select id from iam_browser where actor=? order by created desc offset 4)
                """, actor);
        db.update("""
                insert into iam_browser(id,actor,digest,mode,expires,device)
                values (?,?,?,?,now() + ? * interval '1 second',?)
                """, UUID.randomUUID(), actor, LocalTokens.digest(secret), mode, lifetime.toSeconds(),
                device.substring(0, Math.min(180, device.length())));
        record(actor, "LOGIN_" + mode, actor, req);
        setCookie(req, res, "session", secret, lifetime);
    }

    private void clear(HttpServletRequest req) {
        String current = cookie(req, "session");
        if (current != null) db.update("delete from iam_browser where digest=?", LocalTokens.digest(current));
    }

    void logout(HttpServletRequest req, HttpServletResponse res) {
        find(req, false).ifPresent(id -> record(id.actor(), "LOGOUT", id.actor(), req));
        clear(req);
        setCookie(req, res, "session", "", Duration.ZERO);
    }

    List<Device> devices(Identity self, boolean all) {
        if (all && !directory.current(self.actor()).administrator())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return db.query("""
            select id,actor,mode,device,created,seen,expires from iam_browser
            where (? or actor=?) and
            """ + LIVE + " order by seen desc limit 200", (r,i) ->
                new Device(r.getObject(1,UUID.class), r.getString(2), r.getString(3), r.getString(4),
                        r.getTimestamp(5).toInstant(), r.getTimestamp(6).toInstant(), r.getTimestamp(7).toInstant(),
                        self.id().equals(r.getObject(1,UUID.class))), all, self.actor());
    }

    void revoke(Identity self, UUID id, HttpServletRequest req) {
        String target = db.query("delete from iam_browser where id=? and (actor=? or ?) returning actor",
                r -> r.next() ? r.getString(1) : null, id, self.actor(), directory.current(self.actor()).administrator());
        if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        record(self.actor(), "REVOKE", target, req);
    }

    void record(String actor, String action, String target, HttpServletRequest req) {
        db.update("insert into iam_login_event(actor,action,target,remote) values (?,?,?,?)",
                actor, action, target, req.getRemoteAddr());
    }

    record Event(Instant at, String actor, String action, String target, String remote) {}
    List<Event> events(Identity self, boolean all) {
        if (all && !directory.current(self.actor()).administrator())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return db.query("""
                select created, actor, action, target, remote from iam_login_event
                where ? or actor=? or target=? order by id desc limit 100
                """, (r,n) -> new Event(r.getTimestamp(1).toInstant(), r.getString(2), r.getString(3),
                r.getString(4), r.getString(5)), all, self.actor(), self.actor());
    }
}
