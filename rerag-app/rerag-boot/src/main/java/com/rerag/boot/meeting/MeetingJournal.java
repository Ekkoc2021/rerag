package com.rerag.boot.meeting;

import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Personal review ledger. A decision never creates a booking or dispatch. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/meeting/journal")
public class MeetingJournal {
    public enum Decision { VERIFIED, CHECK_DESK, HANDOFF, ESCALATE }
    public record Record(@NotNull UUID trace, @NotNull Decision decision) {}
    public record Entry(UUID trace, Decision decision, Instant recorded) {}
    private final JdbcTemplate db;
    private final TraceStore traces;
    private final TenantDirectory directory;
    private final Map<String, String> scope;

    public MeetingJournal(JdbcTemplate db, TraceStore traces, TenantDirectory directory,
                          @Value("${rerag.meeting.dimension:}") String dimension,
                          @Value("${rerag.meeting.value:}") String value) {
        this.scope = dimension.isBlank() || value.isBlank() ? Map.of() : Map.of(dimension, value);
        this.db = db;
        this.traces = traces;
        this.directory = directory;
        db.execute("""
                create table if not exists meeting_journal (
                    actor text not null, trace uuid primary key, decision text not null,
                    recorded timestamptz not null default clock_timestamp())
                """);
    }

    @GetMapping("/scope")
    public Map<String, String> scope() {
        if (scope.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return scope;
    }

    AnswerTrace source(String actor, UUID trace) {
        Set<String> grants = directory.current(actor).access().spaces();
        return traces.find(trace.toString())
                .filter(t -> actor.equals(t.userId()) && directory.permitsHistory(actor, t.createdAt()))
                .filter(t -> grants.containsAll(t.knowledgeSpaces()))
                .filter(t -> scope().equals(t.dimensions()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping
    public Entry review(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Record input) {
        AnswerTrace t = source(actor, input.trace());
        if (input.decision() == Decision.VERIFIED && (t.citationCount() == 0 || t.refusalReason() != null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        db.update("""
                insert into meeting_journal(actor,trace,decision) values(?,?,?)
                on conflict(trace) do nothing
                """, actor, input.trace(), input.decision().name());
        return entries(actor, input.trace()).stream().filter(row -> row.decision() == input.decision())
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
    }

    @GetMapping
    public List<Entry> recent(@RequestHeader("X-User-Id") String actor) {
        return entries(actor, null);
    }

    private List<Entry> entries(String actor, UUID trace) {
        return db.query("""
                select trace, decision, recorded from meeting_journal
                where actor=? and (cast(? as uuid) is null or trace=?) order by recorded desc limit 12
                """, (rs, n) -> new Entry(rs.getObject(1, UUID.class), Decision.valueOf(rs.getString(2)),
                        rs.getTimestamp(3).toInstant()), actor, trace, trace)
                .stream().filter(row -> traces.find(row.trace().toString()).filter(t ->
                        actor.equals(t.userId()) && directory.permitsHistory(actor, t.createdAt())
                                && directory.current(actor).access().spaces().containsAll(t.knowledgeSpaces())).isPresent())
                .toList();
    }
}
