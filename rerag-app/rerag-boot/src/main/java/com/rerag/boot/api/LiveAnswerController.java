package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.conversation.ConversationNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Keep the authenticated servlet scope and LabAccess capacity permit for the entire SSE exchange. */
@RestController
@RequestMapping("/api/v1/answers")
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
public final class LiveAnswerController {
    private final ConcurrentMap<UUID, LiveTurn> active = new ConcurrentHashMap<>();
    private final AnswerService service;
    private final ManagedPipeline pipeline;
    private final StreamingChat provider;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final TenantDirectory directory;

    public LiveAnswerController(AnswerService service, ManagedPipeline pipeline, StreamingChat provider,
                                ObjectMapper json, JdbcTemplate db, TenantDirectory directory) {
        this.service = service;
        this.pipeline = pipeline;
        this.provider = provider;
        this.json = json;
        this.db = db;
        this.directory = directory;
        db.execute("""
                create table if not exists live_turn_usage (
                    created timestamptz not null default now(), tenant text not null, mode text not null,
                    outcome text not null, thought boolean not null, fallback boolean not null,
                    first_ms bigint not null, elapsed_ms bigint not null, input int not null,
                    output int not null, reasoning int not null, speed double precision not null)
                """);
        db.execute("alter table live_turn_usage add column if not exists missing_receipt boolean");
        db.execute("create index if not exists live_usage_recent on live_turn_usage(tenant,created)");
    }

    @PostMapping(value="/stream", consumes=MediaType.APPLICATION_JSON_VALUE, produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public void stream(@RequestHeader("X-User-Id") String actor,
                       @RequestHeader(value="X-Rerag-Mode",defaultValue="FAST") LiveTurn.Mode mode,
                       @Valid @RequestBody AnswerRequest body, HttpServletRequest req, HttpServletResponse res)
            throws IOException {
        var tenant = directory.current(actor).tenant();
        var turn = new LiveTurn(mode, actor, provider, json, res.getOutputStream());
        req.setAttribute(LiveTurn.class.getName(), turn);
        pipeline.variant(); // Authorize & pin the agent/strategy before committing HTTP status.
        res.setContentType("text/event-stream;charset=UTF-8");
        res.setHeader("Cache-Control","no-store, no-transform");
        res.setHeader("X-Accel-Buffering","no");
        active.put(turn.id, turn);
        String outcome = "ERROR";
        try (turn) {
            try {
                turn.start();
                AnswerResponse response = service.answer(actor, body);
                pipeline.snapshot(response);
                turn.release(response);
                outcome = response.outcome();
            } catch (CancellationException cancelled) {
                outcome = "CANCELLED";
            } catch (RuntimeException failure) {
                if (turn.stopped()) outcome = "CANCELLED";
                else turn.fault(status(failure));
            }
        } finally {
            active.remove(turn.id);
            record(tenant, outcome, turn.stats());
        }
    }

    private static int status(RuntimeException failure) {
        if (failure instanceof ResponseStatusException error) return error.getStatusCode().value();
        if (failure instanceof UserNotAuthorizedException) return 403;
        if (failure instanceof InvalidRequestFieldException || failure instanceof IllegalArgumentException) return 400;
        if (failure instanceof ConversationNotFoundException) return 404;
        if (failure instanceof RequestIdConflictException) return 409;
        return 503;
    }

    public record Cancel(UUID id) {}

    @PostMapping("/cancel")
    public ResponseEntity<Void> cancel(@RequestHeader("X-User-Id") String actor, @RequestBody Cancel request) {
        LiveTurn turn = request.id() == null ? null : active.get(request.id());
        if (turn == null || !turn.actor.equals(actor)) return ResponseEntity.notFound().build();
        return ResponseEntity.status(turn.cancel() ? 204 : 409).build();
    }

    private void record(String tenant, String outcome, LiveTurn.Stats stats) {
        try {
            db.update("""
                    insert into live_turn_usage(tenant,mode,outcome,thought,fallback,first_ms,elapsed_ms,
                        input,output,reasoning,speed,missing_receipt) values(?,?,?,?,?,?,?,?,?,?,?,?)
                    """, tenant, stats.mode().name(), outcome, stats.thought(), stats.fallback(),
                    stats.firstDeltaMs(), stats.elapsedMs(), stats.inputTokens(), stats.outputTokens(),
                    stats.reasoningTokens(), stats.tokensPerSecond(), stats.missingReceipt());
        } catch (RuntimeException failure) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Live usage unavailable");
        }
    }

    @GetMapping("/metrics")
    public List<Map<String,Object>> metrics(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select mode, count(*) as total, count(*) filter(where thought) as thinking,
                  count(*) filter(where outcome='ANSWER_READY') as answered,
                  count(*) filter(where outcome='ERROR') as errors,
                  count(*) filter(where outcome='CANCELLED') as cancelled,
                  count(*) filter(where fallback) as fallback,
                  count(*) filter(where missing_receipt is distinct from false) as uncertain,
                  percentile_disc(0.95) within group(order by first_ms) filter(where first_ms>=0) as first_ms,
                  percentile_disc(0.95) within group(order by elapsed_ms) as elapsed_ms,
                  round(avg(speed) filter(where speed>0)::numeric,1) as speed,
                  sum(input) as input, sum(output) as output, sum(reasoning) as reasoning
                from live_turn_usage where tenant=? and created>=now()-interval '24 hours'
                group by mode order by mode
                """, directory.current(actor).tenant());
    }
}
