package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.conversation.ConversationStatus;
import com.rerag.service.conversation.ConversationStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Short-lived, tenant-bound trusted frames. No prompts, unverified text or provider fragments. */
@Component
@Profile("lab")
@ConditionalOnProperty(name = "rerag.live.enabled", havingValue = "true")
final class LiveReplay {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Optional<ConversationStore> conversations;
    private final TenantDirectory directory;

    LiveReplay(JdbcTemplate db, ObjectMapper json, Optional<ConversationStore> conversations, TenantDirectory directory) {
        this.db = db;
        this.json = json;
        this.conversations = conversations;
        this.directory = directory;
        db.execute("""
                create table if not exists live_replay (
                    id uuid primary key, tenant text not null, actor text not null, revision bigint not null,
                    fingerprint bytea not null, first_id int not null, last_id int not null,
                    payload bytea not null, expires timestamptz not null)
                """);
        db.execute("create index if not exists live_replay_expiry on live_replay(expires)");
    }

    @Scheduled(fixedDelay = 30000)
    void purge() {
        db.update("delete from live_replay where expires <= now()");
    }

    record Scope(TenantDirectory.Session user, String room, byte[] fingerprint) {}

    Scope scope(TenantDirectory.Session user, AnswerRequest body, String variant, boolean realtime) {
        if (conversations.isEmpty() || realtime || LiveLeases.operation(body) == null) return null;
        var canonical = new AnswerRequest(body.question(), body.dimensions() == null ? null
                : new TreeMap<>(body.dimensions()), body.asOf(), body.conversationId(), body.requestId());
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(List.of(canonical, variant)));
            return new Scope(user, body.conversationId().trim(), hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    boolean save(Scope scope, UUID id, LivePublication frames) {
        if (scope == null) return false;
        var user = scope.user();
        try {
            return db.update("""
                    insert into live_replay(id,tenant,actor,revision,fingerprint,first_id,last_id,payload,expires)
                    values(?,?,?,?,?,?,?,?,now()+interval '2 minutes')
                    """, id, user.tenant(), user.actor(), user.revision(), scope.fingerprint(),
                    frames.first(), frames.last(), frames.bytes()) == 1;
        } catch (RuntimeException unavailable) {
            // Never advertise resume if the publication could not be committed.
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "SSE replay unavailable");
            return false;
        }
    }

    byte[] resume(Scope scope, String turn, String lastId) {
        if (turn == null || lastId == null || !turn.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                || !lastId.matches("[1-9][0-9]{0,8}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (scope == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var user = scope.user();
        conversations.orElseThrow().findByIdAndOwner(scope.room(), user.actor())
                .filter(room -> room.status() == ConversationStatus.ACTIVE)
                .filter(room -> directory.permitsHistory(user.actor(), room.createdAt()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var saved = db.query("""
                select first_id,last_id,payload from live_replay where id=? and tenant=? and actor=?
                  and revision=? and fingerprint=? and expires > now()
                """, (rs, row) -> new LivePublication(rs.getInt(1), rs.getInt(2), rs.getBytes(3)),
                UUID.fromString(turn), user.tenant(), user.actor(), user.revision(), scope.fingerprint());
        if (saved.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        try {
            return saved.getFirst().after(Integer.parseInt(lastId));
        } catch (IllegalArgumentException badCursor) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }
}
