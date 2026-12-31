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

/** Model work stays in the authorized servlet scope. A separate permit follows async delivery. */
@RestController
@RequestMapping("/api/v1/answers")
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
public final class LiveAnswerController {
    private final LiveLeases leases;
    private final LiveReceipts receipts;
    private final Semaphore workers = new Semaphore(6, true);
    private final ConcurrentMap<UUID, LiveTurn> active = new ConcurrentHashMap<>();
    private final AnswerService service;
    private final ManagedPipeline pipeline;
    private final StreamingChat provider;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final TenantDirectory directory;
    private final LiveReplay replay;
    private final Semaphore deliveries = new Semaphore(24);

    public LiveAnswerController(AnswerService service, ManagedPipeline pipeline, StreamingChat provider,
                                ObjectMapper json, JdbcTemplate db, TenantDirectory directory,
                                LiveLeases leases, LiveReceipts receipts, LiveReplay replay) {
        this.replay = replay;
        this.leases = leases;
        this.receipts = receipts;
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
        db.execute("alter table live_turn_usage add column if not exists queue_ms bigint");
        db.execute("alter table live_turn_usage add column if not exists reduced boolean");
        db.execute("alter table live_turn_usage add column if not exists turn_id uuid");
        db.execute("create unique index if not exists live_usage_id on live_turn_usage(turn_id)");
        db.execute("create index if not exists live_usage_recent on live_turn_usage(tenant,created)");
    }

    @PostMapping(value="/stream", consumes=MediaType.APPLICATION_JSON_VALUE, produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public void stream(@RequestHeader("X-User-Id") String actor,
                       @RequestHeader(value="X-Rerag-Mode",defaultValue="FAST") LiveTurn.Mode mode,
                       @Valid @RequestBody AnswerRequest body, HttpServletRequest req, HttpServletResponse res)
            throws IOException {
        if (!deliveries.tryAcquire()) {
            res.setHeader("Retry-After", "1");
            res.setStatus(429);
            return;
        }
        var delivery = new LiveDelivery(deliveries);
        try {
            exchange(actor, mode, body, req, res, delivery);
        } finally {
            delivery.releaseIfSynchronous();
        }
    }

    private void exchange(String actor, LiveTurn.Mode mode, AnswerRequest body, HttpServletRequest req,
                          HttpServletResponse res, LiveDelivery delivery) throws IOException {
        var user = directory.current(actor);
        var tenant = user.tenant();
        var turn = new LiveTurn(mode, actor, provider, json, res.getOutputStream());
        req.setAttribute(LiveTurn.class.getName(), turn);
        String variant = pipeline.variant(); // Authorize & pin the strategy before committing HTTP status.
        var scope = replay.scope(user, body, variant, pipeline.liveBusiness(body.question()));
        res.setContentType("text/event-stream;charset=UTF-8");
        res.setHeader("Cache-Control","no-store, no-transform");
        res.setHeader("X-Accel-Buffering","no");
        res.setHeader("X-Rerag-Node", leases.node);
        String seen = req.getHeader("Last-Event-ID");
        String prior = req.getHeader("X-Rerag-Turn");
        if (seen != null || prior != null) {
            byte[] suffix = replay.resume(scope, prior, seen);
            delivery.send(req, res, suffix);
            return;
        }
        String operation = LiveLeases.operation(body);
        while (!leases.acquire(turn, tenant, operation)) {
            // On reconnect, the previous JVM may still be winding down or its lease may
            // have to expire. Never run two paid generations for the same active request.
            if (turn.millis() > 7000) {
                res.setHeader("Retry-After","2");
                res.setStatus(503);
                return;
            }
            try { Thread.sleep(200); }
            catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                res.setStatus(503);
                return;
            }
        }
        turn.register(tenant, leases, receipts);
        active.put(turn.id, turn);
        String outcome = "ERROR";
        try (turn) {
            try {
                turn.start();
                AnswerResponse response = admittedAnswer(actor, body, turn);
                response = pipeline.deliver(actor,body,response);
                turn.release(response, frames -> replay.save(scope, turn.id, frames),
                        bytes -> delivery.send(req, res, bytes));
                outcome = response.outcome();
            } catch (CancellationException cancelled) {
                outcome = "CANCELLED";
            } catch (RuntimeException failure) {
                if (turn.stopped()) outcome = "CANCELLED";
                else turn.fault(status(failure));
            }
        } finally {
            active.remove(turn.id);
            try { leases.release(turn.id); }
            finally { record(tenant, outcome, turn.id, turn.stats()); }
        }
    }

    private AnswerResponse admittedAnswer(String actor, AnswerRequest body, LiveTurn turn) {
        try {
            if (!workers.tryAcquire(0, TimeUnit.MILLISECONDS)) {
                turn.stage("queued");
                do {
                    turn.check();
                    if (turn.millis() > 10000) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
                } while (!workers.tryAcquire(200, TimeUnit.MILLISECONDS));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Shutdown");
        }
        try {
            turn.admitted();
            return service.answer(actor, body);
        } finally {
            workers.release();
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
        if (request.id() == null) return ResponseEntity.notFound().build();
        int status = leases.cancel(request.id(), directory.current(actor).tenant(), actor);
        LiveTurn turn = active.get(request.id());
        if (status == 204 && turn != null) turn.cancel();
        return ResponseEntity.status(status).build();
    }

    private void record(String tenant, String outcome, UUID turnId, LiveTurn.Stats stats) {
        try {
            db.update("""
                    insert into live_turn_usage(tenant,mode,outcome,thought,fallback,first_ms,elapsed_ms,
                        input,output,reasoning,speed,missing_receipt,queue_ms,reduced,turn_id) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, tenant, stats.mode().name(), outcome, stats.thought(), stats.fallback(),
                    stats.firstDeltaMs(), stats.elapsedMs(), stats.inputTokens(), stats.outputTokens(),
                    stats.reasoningTokens(), stats.tokensPerSecond(), stats.missingReceipt(), stats.queueMs(), stats.reduced(), turnId);
        } catch (RuntimeException failure) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Live usage unavailable");
        }
    }

    @GetMapping("/receipts")
    public List<Map<String,Object>> receipts(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select node,mode, count(*) as attempts, count(*) filter(where complete) as complete,
                  count(*) filter(where result='PENDING' and created>=now()-interval '1 minute') as pending,
                  count(*) filter(where result='PENDING' and created<now()-interval '1 minute') as orphan,
                  count(*) filter(where result='LENGTH') as capped,
                  count(*) filter(where result in ('DEADLINE','IDLE','HEADERS_TIMEOUT')) as timed_out,
                  count(*) filter(where route='BACKUP') as backups,
                  count(*) filter(where result<>'PENDING' and not complete) as missing,
                  percentile_disc(0.95) within group(order by ms) as p95
                from live_generation where route not in ('AUX','AUX_BACKUP') and tenant=? and created>=now()-interval '24 hours'
                group by node,mode order by node,case mode when 'FAST' then 1 when 'DEEP' then 2 else 3 end
                """, directory.current(actor).tenant());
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
                  count(*) filter(where reduced) as reductions,
                  percentile_disc(0.95) within group(order by queue_ms) as queue_ms,
                  percentile_disc(0.95) within group(order by first_ms) filter(where first_ms>=0) as first_ms,
                  percentile_disc(0.95) within group(order by elapsed_ms) as elapsed_ms,
                  round(avg(speed) filter(where speed>0)::numeric,1) as speed,
                  sum(input) as input, sum(output) as output, sum(reasoning) as reasoning
                from live_turn_usage where tenant=? and created>=now()-interval '24 hours'
                group by mode order by mode
                """, directory.current(actor).tenant());
    }
}
