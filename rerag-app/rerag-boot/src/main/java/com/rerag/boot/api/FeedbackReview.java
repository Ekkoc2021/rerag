package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Administrators can only process feedback whose entire original trace scope they can read. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/admin/feedback")
public class FeedbackReview {
    private final JdbcTemplate db;
    private final TenantDirectory directory;
    private final ObjectMapper json;

    public FeedbackReview(JdbcTemplate db, TenantDirectory directory, ObjectMapper json) {
        this.db = db;
        this.directory = directory;
        this.json = json;
    }

    private String allowedSpaces(String actor) {
        var session = directory.current(actor);
        if (!session.administrator()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return json.writeValueAsString(session.access().spaces());
    }

    @GetMapping
    public List<Map<String, Object>> inbox(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select f.trace_id as id,t.question,t.outcome,f.positive,f.note,f.reason,f.suggestion,f.reuse,
                       to_char(f.updated at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"') as updated,
                       f.handled_by as handler,f.handled_at as handled,f.resolution
                from lab_feedback f join answer_trace t on t.trace_id=f.trace_id
                where t.knowledge_spaces::jsonb <@ ?::jsonb
                order by f.handled_at nulls first,f.updated desc,f.trace_id limit 100
                """, allowedSpaces(actor));
    }

    public record Decision(@NotNull Instant updated, @NotBlank @Size(max=600) String resolution) {}

    @PutMapping("/{id}")
    public Map<String, Boolean> resolve(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                                        @Valid @RequestBody Decision decision) {
        int updated = db.update("""
                update lab_feedback f set handled_by=?,handled_at=clock_timestamp(),resolution=?
                from answer_trace t where t.trace_id=f.trace_id and t.knowledge_spaces::jsonb <@ ?::jsonb
                  and f.trace_id=? and f.updated=? and f.handled_at is null
                """, actor, decision.resolution().strip(), allowedSpaces(actor), id, Timestamp.from(decision.updated()));
        if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("resolved", true);
    }
}
