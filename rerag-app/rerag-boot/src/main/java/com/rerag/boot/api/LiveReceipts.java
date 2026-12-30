package com.rerag.boot.api;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** One row per generation attempt. Never persist prompt, reasoning text or credentials.
 * A killed worker leaves a visible PENDING row instead of a fabricated zero-token bill. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
final class LiveReceipts {
    record Entry(String route, String result, long ms, Integer input, Integer output,
                 Integer reasoning, boolean complete) {}

    private final JdbcTemplate db;

    LiveReceipts(JdbcTemplate db) {
        this.db = db;
        db.execute("""
                create table if not exists live_generation (
                  id uuid primary key, turn_id uuid not null, created timestamptz not null default now(),
                  tenant text not null, node text not null, mode text not null, route text not null,
                  result text not null default 'PENDING', ms bigint, input int, output int,
                  reasoning int, complete boolean not null default false)
                """);
        db.execute("create index if not exists live_generation_recent on live_generation(tenant,created)");
    }

    void open(UUID key, UUID turn, String tenant, String node, LiveTurn.Mode mode, String route) {
        db.update("""
                insert into live_generation(id,turn_id,tenant,node,mode,route) values(?,?,?,?,?,?)
                """,key,turn,tenant,node,mode.name(),route);
    }

    void close(UUID key, Entry entry) {
        try {
            db.update("""
                    update live_generation set result=?, ms=?, input=?, output=?, reasoning=?, complete=?
                    where id=? and result='PENDING'
                    """,entry.result(),entry.ms(),entry.input(),entry.output(),entry.reasoning(),entry.complete(),key);
        } catch (RuntimeException failure) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Generation receipt still pending");
        }
    }
}
