package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Short, serialized admissions per provider account. Never keep a JDBC connection or
 * lock during inference. The request window and lease use database time on every node.
 */
@Component
@Profile("lab")
@ConditionalOnProperty(name = "rerag.model-budget.enabled", havingValue = "true")
final class ModelAdmission {
    enum Provider { PRIMARY, SECONDARY }
    enum Lane { ONLINE, DEEP, BACKGROUND }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final MeterRegistry meters;
    private final String pool;
    private final int concurrent, deep, background, rpm, maxOutput;
    private final long tpm;

    ModelAdmission(JdbcTemplate db, PlatformTransactionManager manager, MeterRegistry meters,
                   @Value("${rerag.model-budget.pool:default}") String pool,
                   @Value("${rerag.model-budget.concurrent:16}") int concurrent,
                   @Value("${rerag.model-budget.deep:4}") int deep,
                   @Value("${rerag.model-budget.background:2}") int background,
                   @Value("${rerag.model-budget.rpm:300}") int rpm,
                   @Value("${rerag.model-budget.tpm:3000000}") long tpm,
                   @Value("${rerag.model-budget.max-output:4096}") int maxOutput) {
        if (!pool.matches("[a-z0-9_-]{1,40}") || concurrent < 1 || deep < 1 || background < 1
                || rpm < 1 || tpm < 1 || maxOutput < 1 || maxOutput > 131072)
            throw new IllegalArgumentException("Invalid rerag.model-budget configuration");
        this.pool = pool;
        this.concurrent = concurrent;
        this.deep = deep;
        this.background = background;
        this.rpm = rpm;
        this.tpm = tpm;
        this.maxOutput = maxOutput;
        this.db = db;
        this.meters = meters;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(2);
        db.execute("create table if not exists model_pool (account varchar(64) primary key)");
        db.execute("""
                create table if not exists model_reservation (
                    id uuid primary key, account varchar(64) not null, lane varchar(16) not null,
                    started timestamp with time zone not null, active boolean not null,
                    reserved bigint not null, actual bigint)
                """);
        db.execute("create index if not exists model_recent on model_reservation(account,started)");
        for (Provider p : Provider.values()) {
            db.update("insert into model_pool(account) values (?) on conflict do nothing", account(p));
        }
    }

    private String account(Provider provider) { return pool + "-" + provider.name(); }

    int cap(Integer requested) { return requested == null ? maxOutput : Math.min(maxOutput, requested); }

    // Approximate text upper budget, including per-message framing. This is not a bill.
    static long text(String content) {
        return 16L + content.getBytes(StandardCharsets.UTF_8).length;
    }

    static long input(Prompt prompt) {
        return prompt.getInstructions().stream().mapToLong(m -> text(m.getText())).sum();
    }

    static final class Denied extends ResponseStatusException {
        final String reason;
        Denied(String reason) {
            super("store".equals(reason) ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.TOO_MANY_REQUESTS,
                    "Model admission: " + reason);
            this.reason = reason;
        }
    }

    Reservation reserve(Provider provider, Lane lane, long tokens) {
        var id = UUID.randomUUID();
        try {
            tx.executeWithoutResult(status -> admit(account(provider), lane, tokens, id));
        } catch (RuntimeException failure) {
            var denial = failure instanceof Denied d ? d : new Denied("store");
            meters.counter("rerag.model.rejected", "provider", provider.name(), "lane", lane.name(),
                    "reason", denial.getReason()).increment();
            throw denial;
        }
        meters.counter("rerag.model.admitted", "provider", provider.name(), "lane", lane.name()).increment();
        return new Reservation(id, provider, tokens);
    }

    Reservation reserve(ResourceCatalog.Resource resource, long revision, Lane lane, long tokens) {
        var id = UUID.randomUUID();
        String account = "dyn:" + resource.group();
        try {
            tx.executeWithoutResult(status -> {
                db.queryForObject("select account from model_pool where account=? for update", String.class, account);
                if (db.queryForObject("select revision from model_revision where singleton=1", Long.class) != revision)
                    throw new Denied("changed");
                checkAndInsert(account, lane, tokens, id, resource.slots(), resource.rpm(), resource.tpm());
            });
            return new Reservation(id, Provider.PRIMARY, tokens);
        } catch (Denied d) {
            throw d;
        } catch (RuntimeException failed) {
            throw new Denied("store");
        }
    }

    private void admit(String account, Lane lane, long tokens, UUID id) {
        db.queryForObject("select account from model_pool where account=? for update", String.class, account);
        checkAndInsert(account, lane, tokens, id, concurrent, rpm, tpm);
    }

    private void checkAndInsert(String account, Lane lane, long tokens, UUID id,
                                int concurrent, int rpm, long tpm) {
        Instant now = db.queryForObject("select current_timestamp", Timestamp.class).toInstant();
        Timestamp window = Timestamp.from(now.minusSeconds(60));
        // A node that disappears cannot leak a permit forever. Provider deadlines must be below 120s.
        db.update("""
                delete from model_reservation where account=? and started<? and (not active or started<?)
                """, account, window, Timestamp.from(now.minusSeconds(120)));
        var used = db.queryForObject("""
                select count(case when active then 1 end),
                       count(case when active and lane=? then 1 end),
                       count(case when started>=? then 1 end),
                       coalesce(sum(case when started>=? then coalesce(actual,reserved) else 0 end),0)
                  from model_reservation where account=?
                """, (rs, row) -> new Used(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getLong(4)),
                lane.name(), window, window, account);
        if (used.total >= concurrent) throw new Denied("busy");
        if ((lane == Lane.DEEP && used.lane >= deep) || (lane == Lane.BACKGROUND && used.lane >= background))
            throw new Denied("lane");
        if (used.requests >= rpm) throw new Denied("rpm");
        if (tokens <= 0 || tokens > tpm - used.tokens) throw new Denied("tpm");
        db.update("""
                insert into model_reservation(id,account,lane,started,active,reserved)
                values (?,?,?,?,true,?)
                """, id, account, lane.name(), Timestamp.from(now), tokens);
    }

    private record Used(int total, int lane, int requests, long tokens) {}

    final class Reservation implements AutoCloseable {
        private final UUID id;
        private final Provider provider;
        private final long estimate;
        private Long actual;
        private Integer inputTokens, outputTokens;
        Integer input() { return inputTokens; }
        Integer output() { return outputTokens; }

        Reservation(UUID id, Provider provider, long estimate) {
            this.id = id;
            this.provider = provider;
            this.estimate = estimate;
        }

        void receipt(Integer input, Integer output) {
            if (input != null && input > 0 && output != null && output > 0) {
                inputTokens = input;
                outputTokens = output;
                actual = (long) input + output;
            }
        }

        @Override public void close() {
            // Missing receipts retain the full reservation. Never replay a paid call on ledger failure.
            try {
                tx.executeWithoutResult(status -> {
                    if (db.update("update model_reservation set active=false,actual=? where id=? and active",
                            actual, id) != 1) throw new IllegalStateException("Reservation expired");
                });
                String outcome = actual == null ? "missing" : actual > estimate ? "overrun" : "complete";
                meters.counter("rerag.model.settled", "provider", provider.name(), "outcome", outcome).increment();
            } catch (RuntimeException failure) {
                meters.counter("rerag.model.settlement.failed", "provider", provider.name()).increment();
            }
        }
    }
}
