package com.rerag.boot.iam;

import static org.springframework.http.HttpStatus.*;

import com.rerag.boot.api.EnterpriseIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Hash outside the directory lock. Recheck the proof and membership inside the write transaction. */
@Service
@Profile("lab")
public final class AccountService {
    private final JdbcTemplate db;
    private final TenantDirectory directory;
    private final BrowserSessions sessions;
    private final TransactionTemplate tx;
    private final Path bootstrap;
    private final boolean external;
    private final Semaphore hashing = new Semaphore(4);
    private final Pbkdf2PasswordEncoder passwords = new Pbkdf2PasswordEncoder("", 16, 600000,
            Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private final String dummy = passwords.encode(LocalTokens.generate());

    public AccountService(JdbcTemplate db, TenantDirectory directory, BrowserSessions sessions,
                          PlatformTransactionManager manager, Optional<EnterpriseIdentity> oidc,
                          @Value("${rerag.identity.bootstrap-file:/run/secrets/lab.users}") String file) {
        this.db = db;
        this.directory = directory;
        this.sessions = sessions;
        this.tx = new TransactionTemplate(manager);
        this.bootstrap = Path.of(file);
        this.external = oidc.isPresent();
    }

    record Proof(String actor, String password, String code) {
        @Override public String toString() { return "Proof[redacted]"; }
    }
    record Secret(String code) {
        @Override public String toString() { return "Secret[redacted]"; }
    }

    boolean external() { return external; }

    private boolean allow(String subject, int limit) {
        Integer count = db.queryForObject("""
            insert into iam_login_limit(subject, until_at, attempts) values (?,now()+interval '5 minutes',1)
            on conflict(subject) do update set
              attempts=case when iam_login_limit.until_at<=now() then 1 else iam_login_limit.attempts+1 end,
              until_at=case when iam_login_limit.until_at<=now() then excluded.until_at else iam_login_limit.until_at end
            returning attempts
            """, Integer.class, subject);
        return count != null && count <= limit;
    }

    private void start(String actor, String group, HttpServletRequest req) {
        if (external) throw new ResponseStatusException(FORBIDDEN);
        if (actor == null || !actor.matches("[a-zA-Z0-9_-]{1,64}")) throw new ResponseStatusException(BAD_REQUEST);
        if (!allow("ip:" + req.getRemoteAddr(), 90) || !allow(group + actor, 8) || !hashing.tryAcquire()) {
            throw new ResponseStatusException(TOO_MANY_REQUESTS);
        }
    }

    private String encoded(String actor) {
        return db.query("select encoded from iam_password where actor=?",
                r -> r.next() ? r.getString(1) : null, actor);
    }

    private void fail(String actor, HttpServletRequest req) {
        sessions.record(actor, "DENIED", actor, req);
        throw new ResponseStatusException(UNAUTHORIZED);
    }

    private void lockActive(String actor) {
        db.queryForObject("select revision from iam_policy for update", Long.class);
        if (!directory.session(actor).access().active()) throw new ResponseStatusException(UNAUTHORIZED);
    }

    void login(Proof input, HttpServletRequest req, HttpServletResponse res) {
        String actor = input.actor();
        start(actor, "login:", req);
        try {
            String hash = encoded(actor);
            if (input.password() == null || input.password().length() > 128 ||
                    !passwords.matches(input.password(), hash == null ? dummy : hash) ||
                    hash == null || !directory.session(actor).access().active()) fail(actor, req);
            tx.executeWithoutResult(status -> {
                lockActive(actor);
                if (!hash.equals(encoded(actor))) throw new ResponseStatusException(UNAUTHORIZED);
                db.update("delete from iam_login_limit where subject=? or until_at<now()", "login:" + actor);
                sessions.create(req, res, actor, "PASSWORD", null);
            });
        } finally {
            hashing.release();
        }
    }

    // An operator-provisioned credential can initialize a bootstrap account exactly once.
    private boolean bootstrapMatches(String actor, String proof) {
        if (proof.length() < 32 || !Files.isRegularFile(bootstrap)) return false;
        var seeds = new Properties();
        try (var in = Files.newInputStream(bootstrap)) {
            seeds.load(in);
        } catch (IOException e) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
        String expected = seeds.getProperty(actor);
        return expected != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                proof.getBytes(StandardCharsets.UTF_8));
    }

    private boolean accepts(String actor, String code, String hash) {
        var session = directory.session(actor);
        if (!session.access().active()) return false;
        if (code.matches("[A-Za-z0-9_-]{43}") && Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from iam_invite where actor=? and expires>now() and digest=?
                union all select 1 from iam_password where actor=? and recovery=?)
                """, Boolean.class, actor, LocalTokens.digest(code), actor, LocalTokens.digest(code)))) return true;
        return hash == null && session.bootstrap() && bootstrapMatches(actor, code);
    }

    Secret setPassword(Proof input, BrowserSessions.Identity self, HttpServletRequest req) {
        String actor = input.actor();
        boolean change = self != null;
        if (change && !self.actor().equals(actor)) throw new ResponseStatusException(FORBIDDEN);
        String password = input.password();
        if (password == null || password.length() < 12 || password.length() > 128 ||
                password.isBlank() || password.equalsIgnoreCase(actor) || password.equals(input.code()))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        start(actor, "reset:", req);
        try {
            String hash = encoded(actor);
            String proof = input.code();
            if (proof == null || proof.isBlank() || proof.length() > 256 ||
                    !(change ? hash != null && passwords.matches(proof, hash) : accepts(actor, proof, hash)))
                fail(actor, req);
            if (hash != null && passwords.matches(password, hash))
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            String encoded = passwords.encode(password);
            String recovery = LocalTokens.generate();
            tx.executeWithoutResult(status -> {
                lockActive(actor);
                if (!java.util.Objects.equals(hash, encoded(actor)) ||
                        (!change && !accepts(actor, proof, hash))) throw new ResponseStatusException(UNAUTHORIZED);
                db.update("""
                    insert into iam_password(actor,encoded,recovery) values(?,?,?) on conflict(actor)
                    do update set encoded=excluded.encoded,recovery=excluded.recovery,changed=now()
                    """, actor, encoded, LocalTokens.digest(recovery));
                invalidate(actor);
                sessions.record(actor, change ? "CHANGE" : "SET_PASSWORD", actor, req);
            });
            return new Secret(recovery);
        } finally {
            hashing.release();
        }
    }

    record AppKey(java.util.UUID id, String label, java.time.Instant expires) {}

    java.util.List<AppKey> keys(String actor) {
        return db.query("select id,label,expires from iam_app_key where actor=? and expires>now() order by created desc",
                (r,n) -> new AppKey(r.getObject(1, java.util.UUID.class), r.getString(2),
                        r.getTimestamp(3).toInstant()),actor);
    }

    Secret issueKey(String actor, String password, String label, int days, HttpServletRequest req) {
        if (label == null || label.isBlank() || label.length() > 48 || days < 1 || days > 30)
            throw new ResponseStatusException(BAD_REQUEST);
        start(actor, "key:", req);
        try {
            String hash = encoded(actor);
            if (hash == null || password == null || password.length() > 128 || !passwords.matches(password,hash))
                fail(actor, req);
            return tx.execute(status -> {
                lockActive(actor);
                if (!hash.equals(encoded(actor))) throw new ResponseStatusException(UNAUTHORIZED);
                if (keys(actor).size() >= 5) throw new ResponseStatusException(CONFLICT);
                String key = "ra_" + LocalTokens.generate();
                db.update("delete from iam_app_key where expires<=now()");
                db.update("""
                    insert into iam_app_key(id,actor,label,digest,expires)
                    values(?,?,?,?,now()+? * interval '1 day')
                    """, java.util.UUID.randomUUID(), actor, label.strip(), LocalTokens.digest(key), days);
                sessions.record(actor, "KEY_ISSUED", actor, req);
                return new Secret(key);
            });
        } finally {
            hashing.release();
        }
    }

    void removeKey(String actor, java.util.UUID id, HttpServletRequest req) {
        if (db.update("delete from iam_app_key where actor=? and id=?", actor, id) != 1)
            throw new ResponseStatusException(NOT_FOUND);
        sessions.record(actor, "KEY_REVOKED", actor, req);
    }

    public boolean apiAccess(String actor, String header, String route) {
        if (external || !header.matches("Bearer ra_[A-Za-z0-9_-]{43}")) return false;
        // A service credential never inherits administration, publication, history or account access.
        boolean allowed = switch (route) {
            case "GET /api/v1/iam/me", "POST /api/v1/answers", "POST /api/v1/answers/stream",
                 "POST /api/v1/conversations", "POST /api/v1/answers/cancel" -> true;
            default -> route.matches("GET /api/v1/knowledge-bases/[a-zA-Z0-9_-]+/documents");
        };
        return allowed && Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from iam_app_key where actor=? and digest=? and expires>now())
                """,Boolean.class,actor,LocalTokens.digest(header.substring(7))));
    }

    private void invalidate(String actor) {
        db.update("delete from iam_app_key where actor=?", actor);
        db.update("delete from iam_browser where actor=?", actor);
        db.update("delete from iam_token where actor=?", actor);
        db.update("delete from iam_invite where actor=?", actor);
        db.update("delete from iam_login_limit where subject in (?,?)", "login:" + actor, "reset:" + actor);
    }

    Secret invite(String admin, String actor, HttpServletRequest req) {
        if (external) throw new ResponseStatusException(FORBIDDEN);
        return tx.execute(status -> {
            lockActive(actor);
            if (!directory.session(admin).administrator() || directory.session(actor).administrator())
                throw new ResponseStatusException(FORBIDDEN);
            String code = LocalTokens.generate();
            invalidate(actor);
            // Prevent reuse of a bootstrap setup credential, including after the invitation expires.
            db.update("""
                insert into iam_password(actor,encoded) values(?,?)
                on conflict(actor) do update set encoded=excluded.encoded, recovery=null, changed=now()
                """, actor, dummy);
            db.update("insert into iam_invite(actor,digest,expires) values(?,?,now()+interval '30 minutes')",
                    actor, LocalTokens.digest(code));
            sessions.record(admin, "INVITE", actor, req);
            return new Secret(code);
        });
    }
}
