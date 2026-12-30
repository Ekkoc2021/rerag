package com.rerag.boot.api;

import java.util.UUID;
import java.util.concurrent.CancellationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The database clock arbitrates cancel vs commit, including when the request arrives at a peer.
 * Each lease operation releases its connection immediately.
 */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
final class LiveLeases {
    private final JdbcTemplate db;
    final String node;

    LiveLeases(JdbcTemplate db, @Value("${rerag.live.node:local}") String node) {
        if (!node.matches("[a-z0-9-]{1,32}")) throw new IllegalArgumentException("Live node name");
        this.db = db;
        this.node = node;
        db.execute("""
                create table if not exists live_lease (
                  id uuid primary key, tenant text not null, actor text not null, node text not null,
                  operation text, state text not null, expires timestamptz not null,
                  unique(tenant,actor,operation))
                """);
        db.execute("create index if not exists live_expiry on live_lease(expires)");
    }

    static String operation(AnswerRequest request) {
        if (request.conversationId() == null || request.requestId() == null) return null;
        String room = request.conversationId().trim(), client = request.requestId().trim();
        if (room.isEmpty() || client.isEmpty()) return null;
        return room.length() + ":" + room + client;
    }

    boolean acquire(LiveTurn turn, String tenant, String operation) {
        db.update("delete from live_lease where expires<=now()");
        return db.update("""
                insert into live_lease(id,tenant,actor,node,operation,state,expires)
                values(?,?,?,?,?,'RUNNING',now()+interval '6 seconds') on conflict do nothing
                """, turn.id,tenant,turn.actor,node,operation) == 1;
    }

    void renew(UUID id) {
        if (db.update("""
                update live_lease set expires=now()+interval '6 seconds'
                where id=? and state='RUNNING' and expires>now()
                """, id) != 1) throw new CancellationException("No longer owner");
    }

    void commit(UUID id) {
        if (db.update("""
                update live_lease set state='COMMITTING', expires=now()+interval '30 seconds'
                where id=? and state='RUNNING' and expires>now()
                """, id) != 1) throw new CancellationException("Cannot publish cancelled or expired work");
    }

    int cancel(UUID id, String tenant, String actor) {
        if (db.update("""
                update live_lease set state='CANCELLED' where id=? and tenant=? and actor=?
                and state='RUNNING' and expires>now()
                """,id,tenant,actor) == 1) return 204;
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from live_lease where id=? and tenant=? and actor=?
                  and state='COMMITTING' and expires>now())
                """,Boolean.class,id,tenant,actor)) ? 409 : 404;
    }

    void release(UUID id) {
        db.update("delete from live_lease where id=?", id);
    }
}
