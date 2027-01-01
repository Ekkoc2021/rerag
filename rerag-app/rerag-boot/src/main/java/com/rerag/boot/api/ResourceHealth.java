package com.rerag.boot.api;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;

/** Rate limits affect siblings. Invalid credentials affect only the rejected alias. */
final class ResourceHealth {
    private final JdbcTemplate db;
    private final Map<String,ModelCircuit> breakers = new ConcurrentHashMap<>();

    ResourceHealth(JdbcTemplate db) {
        this.db = db;
        db.execute("""
                create table if not exists model_cooldown (
                  scope varchar(40) primary key, until_at timestamp with time zone, code int)
                """);
    }

    static final class Rejection extends RuntimeException {
        final int status;
        final long seconds;
        Rejection(int status, java.net.http.HttpHeaders headers) {
            super("Model HTTP " + status);
            this.status = status;
            String delay = headers.firstValue("Retry-After").orElse("");
            seconds = delay.matches("[0-9]{1,8}") ? Math.clamp(Long.parseLong(delay),1,86400) :
                    status == 429 ? 60 : 300;
        }
        boolean retryable() {
            return switch (status) {
                case 401,403,429,502,503,504 -> true;
                default -> false;
            };
        }
    }

    ModelCircuit circuit(String id) {
        return breakers.computeIfAbsent(id, ignored -> new ModelCircuit(System::nanoTime,Duration.ofSeconds(30)));
    }

    void reject(ResourceCatalog.Resource r, Rejection failure) {
        if (!Set.of(401,403,429).contains(failure.status)) return;
        String scope = failure.status == 429 ? "g:"+r.group() : "k:"+r.id();
        var now = db.queryForObject("select current_timestamp",java.sql.Timestamp.class).toInstant();
        db.update("insert into model_cooldown(scope) values (?) on conflict do nothing",scope);
        var until = java.sql.Timestamp.from(now.plusSeconds(failure.seconds));
        db.update("update model_cooldown set until_at=?, code=? where scope=? and (until_at is null or until_at<?)",
                until,failure.status,scope,until);
    }

    Map<String,Integer> paused() {
        var pauses = new HashMap<String,Integer>();
        db.query("select scope,code from model_cooldown where until_at>current_timestamp",
                rs -> { pauses.put(rs.getString(1),rs.getInt(2)); });
        return pauses;
    }

    String state(ResourceCatalog.Resource r, Map<String,Integer> pauses) {
        if (!r.enabled()) return "OFF";
        if (pauses.containsKey("k:"+r.id())) return "AUTH";
        if (pauses.containsKey("g:"+r.group())) return "COOLING";
        return circuit(r.id()).state().name();
    }
}
