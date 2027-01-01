package com.rerag.boot.iam;

import static com.rerag.boot.iam.DirectoryEditor.require;

import com.rerag.boot.api.EnterpriseIdentity;
import com.rerag.boot.api.IdentityProperties;
import com.rerag.boot.api.UserGrantResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

/**
 * Each deployment owns one database. Web requests pin one consistent authorization snapshot.
 * Background workers have no request and therefore always read the latest committed policy.
 */
@Service
@Profile("lab")
@EnableConfigurationProperties(DirectorySettings.class)
public final class TenantDirectory implements UserGrantResolver {
    private static final String SESSION = TenantDirectory.class.getName() + ".session";
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final String tenant;
    private final Set<String> administrators;
    private final Set<String> spaces;
    private final boolean oidc;
    private volatile Snapshot cached;

    public record Session(String tenant, long revision, String actor, boolean administrator,
                          boolean bootstrap, DirectoryPolicy.Access access) {}
    public record DirectoryView(String tenant, long revision, DirectoryPolicy policy,
                                Set<String> spaces, Set<String> builtIns, Set<String> administrators,
                                Permission[] permissions, boolean localTokens) {}
    public record IssuedToken(long revision, String token, Instant expiresAt) {
        @Override public String toString() { return "IssuedToken[redacted]"; }
    }
    private record Snapshot(long revision, DirectoryPolicy policy) {}

    public TenantDirectory(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json,
                           @Value("${rerag.deployment}") String tenant, DirectorySettings settings,
                           IdentityProperties initial, Optional<EnterpriseIdentity> issuer) {
        this.db = db;
        this.transaction = new TransactionTemplate(manager);
        this.json = json;
        this.tenant = tenant;
        this.oidc = issuer.isPresent();
        var seed = settings.bootstrap(tenant, initial);
        this.administrators = Set.copyOf(settings.administrators());
        this.spaces = Set.copyOf(settings.tenants().get(tenant).spaces());
        transaction.executeWithoutResult(status -> initialize(seed));
    }

    private void initialize(DirectoryPolicy seed) {
        // Serialize first boot of multiple replicas, including CREATE TABLE.
        db.execute("select pg_advisory_xact_lock(73011001)");
        LoginSchema.install(db);
        db.execute("""
                create table if not exists iam_policy (
                  singleton boolean primary key default true check(singleton),
                  tenant text not null unique, revision bigint not null, payload jsonb not null);
                create table if not exists iam_event (
                  revision bigint primary key, created timestamptz not null default clock_timestamp(),
                  actor text not null, operation text not null, target text not null);
                create table if not exists iam_token (
                  actor text primary key, digest bytea not null, expires_at timestamptz not null)
                """);
        db.update("""
                insert into iam_policy(tenant, revision, payload) values (?, 1, ?::jsonb)
                on conflict(singleton) do nothing
                """, tenant, json.writeValueAsString(seed));
        var current = read(false).policy();
        for (var admin : administrators) {
            var account = current.users().get(admin);
            if (account == null || !account.bootstrap() || !current.access(admin).active()) {
                throw new IllegalStateException("Administrator must be an active bootstrap account");
            }
        }
        new DirectoryEditor(current, administrators, spaces).finish(Instant.EPOCH);
    }

    private Snapshot read(boolean lock) {
        // Check PostgreSQL on every request. Reuse only a verified, immutable revision.
        Snapshot known = cached;
        long version = known == null ? -1 : known.revision();
        String sql = """
                select revision, case when revision <> ? then payload::text end
                from iam_policy where tenant=?
                """;
        Snapshot result = db.queryForObject(sql + (lock ? " for update" : ""), (rs, row) -> {
            if (known != null && known.revision() == rs.getLong(1)) return known;
            return new Snapshot(rs.getLong(1), json.readValue(rs.getString(2), DirectoryPolicy.class));
        }, version, tenant);
        if (!lock) cached = result;
        return result;
    }

    public Session session(String actor) {
        var snapshot = read(false);
        var account = snapshot.policy.users().get(actor);
        var access = snapshot.policy.access(actor);
        boolean bootstrap = account != null && account.bootstrap();
        return new Session(tenant, snapshot.revision, actor,
                bootstrap && access.active() && administrators.contains(actor), bootstrap, access);
    }

    public boolean matchesLocal(Session session, String header) {
        if (oidc || session.bootstrap() || !session.access().active()) return false;
        return db.query("""
                select digest from iam_token join iam_policy on tenant=? and revision=?
                where actor=? and expires_at > clock_timestamp()
                """, rs -> rs.next() && LocalTokens.matches(rs.getBytes(1), header),
                tenant, session.revision(), session.actor());
    }

    public void bind(HttpServletRequest request, Session session) {
        request.setAttribute(SESSION, session);
    }

    public Session current(String actor) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                && attrs.getRequest().getAttribute(SESSION) instanceof Session authenticated) {
            require(authenticated.actor().equals(actor), HttpStatus.FORBIDDEN);
            return authenticated;
        }
        return session(actor);
    }

    @Override
    public Optional<Set<String>> resolve(String actor) {
        if (actor == null || actor.isBlank()) return Optional.empty();
        var access = current(actor).access();
        return access.active() && !access.spaces().isEmpty() ? Optional.of(access.spaces()) : Optional.empty();
    }

    @Override
    public boolean permitsHistory(String actor, Instant createdAt) {
        var access = current(actor).access();
        return access.has(Permission.READ) && createdAt.isAfter(access.historyAfter());
    }

    @Override
    public Set<String> withdrawalSpaces(String actor, String documentId) {
        return current(actor).access().withdrawalSpaces(documentId);
    }

    DirectoryView directory() {
        var snapshot = read(false);
        return new DirectoryView(tenant, snapshot.revision, snapshot.policy, spaces,
                DirectorySettings.BUILT_INS.keySet(), administrators, Permission.values(), !oidc);
    }

    List<Map<String, Object>> events() {
        return db.queryForList("select * from iam_event order by revision desc limit 100");
    }

    long edit(String actor, long revision, String operation, String target, Consumer<DirectoryEditor> edit) {
        return transaction.execute(status -> {
            var before = lockForAdmin(actor, revision);
            var draft = new DirectoryEditor(before, administrators, spaces);
            edit.accept(draft);
            var next = draft.finish(databaseTime());
            for (String id : before.users().keySet()) {
                if (before.access(id).active() && !next.access(id).active()) {
                    removeToken(id);
                    LoginSchema.disable(db, id);
                }
            }
            return commit(actor, revision, operation, target, next);
        });
    }

    IssuedToken issue(String actor, long revision, String target) {
        return transaction.execute(status -> {
            var policy = lockForAdmin(actor, revision);
            require(!oidc && policy.access(target).active() && !policy.users().get(target).bootstrap(),
                    HttpStatus.FORBIDDEN);
            String token = LocalTokens.generate();
            Instant expires = databaseTime().plus(24, ChronoUnit.HOURS);
            db.update("""
                    insert into iam_token(actor,digest,expires_at) values (?,?,?)
                    on conflict(actor) do update set digest=excluded.digest, expires_at=excluded.expires_at
                    """, target, LocalTokens.digest(token), Timestamp.from(expires));
            long updated = commit(actor, revision, "ISSUE_TOKEN", target, policy);
            return new IssuedToken(updated, token, expires);
        });
    }

    long revoke(String actor, long revision, String target) {
        return transaction.execute(status -> {
            var policy = lockForAdmin(actor, revision);
            require(removeToken(target) == 1, HttpStatus.NOT_FOUND);
            return commit(actor, revision, "REVOKE_TOKEN", target, policy);
        });
    }

    private DirectoryPolicy lockForAdmin(String actor, long revision) {
        var snapshot = read(true);
        require(administrators.contains(actor) && snapshot.policy.access(actor).active(), HttpStatus.FORBIDDEN);
        require(snapshot.revision == revision, HttpStatus.CONFLICT);
        return snapshot.policy;
    }

    private int removeToken(String target) {
        return db.update("delete from iam_token where actor=?", target);
    }

    private Instant databaseTime() {
        return db.queryForObject("select clock_timestamp()", Timestamp.class).toInstant();
    }

    private long commit(String actor, long revision, String operation, String target, DirectoryPolicy policy) {
        int changed = db.update("""
                update iam_policy set payload=?::jsonb, revision=revision+1 where tenant=? and revision=?
                """, json.writeValueAsString(policy), tenant, revision);
        require(changed == 1, HttpStatus.CONFLICT);
        db.update("insert into iam_event(revision,actor,operation,target) values (?,?,?,?)",
                revision + 1, actor, operation, target);
        return revision + 1;
    }
}
