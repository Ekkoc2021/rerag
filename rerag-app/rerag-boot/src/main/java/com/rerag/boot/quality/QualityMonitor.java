package com.rerag.boot.quality;

import static com.rerag.boot.quality.QualityStore.require;

import com.rerag.boot.governance.AgentRegistry;
import com.rerag.boot.quality.Quality.*;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** One opt-in recurring replay per deployment. Scheduling and enqueue commit together across replicas. */
@RestController
@RequestMapping("/api/v1/quality/monitor")
@Profile("lab")
public class QualityMonitor {
    @Value("${rerag.role:combined}")
    private String role = "combined";
    public record Change(@PositiveOrZero int previous, UUID template, @Min(15) @Max(10080) int minutes) {}
    public record Watch(int revision, String actor, UUID template, int minutes, Instant due, UUID last, String state) {}
    public record Event(int revision, String state, UUID run, Instant created) {}
    public record View(Watch watch, List<Event> history, boolean judgeReady) {}

    private final QualityStore store;
    private final QualityQueue queue;
    private final QualityAccess access;
    private final AgentRegistry agents;
    private final SemanticJudge judge;
    private final boolean workers;
    private final AtomicInteger alarm = new AtomicInteger();
    private final MeterRegistry meters;

    QualityMonitor(QualityStore store, QualityQueue queue, QualityAccess access, AgentRegistry agents,
                   SemanticJudge judge, MeterRegistry meters, @Value("${rerag.quality.workers:true}") boolean workers) {
        this.store = store;
        this.queue = queue;
        this.access = access;
        this.agents = agents;
        this.judge = judge;
        this.workers = workers;
        this.meters = meters;
        meters.gauge("rerag.quality.monitor.alert",alarm);
    }

    private Watch current() {
        return store.db.query("""
                select * from quality_watch where tenant=? order by revision desc limit 1
                """, (rs,n) -> new Watch(rs.getInt("revision"),rs.getString("actor"),
                rs.getObject("template",UUID.class),rs.getInt("minutes"),rs.getTimestamp("due").toInstant(),
                rs.getObject("last_run",UUID.class),rs.getString("state")),store.tenant)
                .stream().findFirst().orElse(new Watch(0,"",null,1440,null,null,"OFF"));
    }

    @GetMapping
    public View view(@RequestHeader("X-User-Id") String actor) {
        var scope = access.scope(actor);
        var watch = current();
        var history = store.db.query("""
                select revision,state,run,created from quality_event where tenant=? and created>?
                order by seq desc limit 30
                """,(rs,n) -> new Event(rs.getInt(1),rs.getString(2),rs.getObject(3,UUID.class),
                rs.getTimestamp(4).toInstant()),store.tenant,java.sql.Timestamp.from(scope.historyAfter()));
        return new View(watch,history,judge.enabled());
    }

    @PutMapping
    public View configure(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Change body) {
        access.scope(actor);
        return store.write(() -> {
            var old = current();
            require(old.revision() == body.previous(),HttpStatus.CONFLICT);
            if (body.template() != null) {
                require(old.template() == null, HttpStatus.CONFLICT);
                var previous = store.db.query("""
                        select last_run from quality_watch where tenant=? and last_run is not null
                        order by revision desc limit 1
                        """,(rs,n) -> rs.getObject(1,UUID.class),store.tenant);
                if (!previous.isEmpty()) {
                    var status = store.run(previous.getFirst()).status();
                    require(status != Status.RUNNING && status != Status.QUEUED,HttpStatus.CONFLICT);
                }
                validate(actor,body.template());
            } else require(old.template() != null,HttpStatus.CONFLICT);
            String state = body.template() == null ? "OFF" : "ARMED";
            store.db.update("""
                    insert into quality_watch(tenant,revision,actor,template,minutes,state) values(?,?,?,?,?,?)
                    """,store.tenant,old.revision()+1,actor,body.template(),body.minutes(),state);
            event(old.revision()+1,state,body.template());
            return view(actor);
        });
    }

    private Start validate(String actor, UUID template) {
        Run run = store.run(template);
        access.scope(actor).require(run,store.suite(run.dataset()).dataset());
        require(run.status() == Status.COMPLETE, HttpStatus.CONFLICT);
        agents.evaluationBinding(run.candidate());
        if (run.baseline() != null) agents.evaluationBinding(run.baseline());
        Start spec = store.spec(template);
        require(!Boolean.TRUE.equals(spec.semantic()) || judge.enabled(),HttpStatus.SERVICE_UNAVAILABLE);
        return spec;
    }

    private void event(int revision, String state, UUID run) {
        store.db.update("insert into quality_event(tenant,revision,state,run) values(?,?,?,?)",
                store.tenant,revision,state,run);
        meters.counter("rerag.quality.transitions","state",state).increment();
    }

    private void transition(Watch watch, String state) {
        if (watch.state().equals(state)) return;
        store.db.update("update quality_watch set state=? where tenant=? and revision=?",
                state,store.tenant,watch.revision());
        event(watch.revision(),state,watch.last());
    }

    @Scheduled(fixedDelay=15000, initialDelay=10000)
    void tick() {
        if (!workers || "api".equals(role)) return;
        try {
            store.write(() -> {
                inspect(current());
                return true;
            });
            alarm.set(switch (current().state()) {
                case "OFF", "ARMED", "RUNNING", "PASS" -> 0;
                default -> 1;
            });
        } catch (RuntimeException error) {
            alarm.set(1);
            meters.counter("rerag.quality.scheduler.errors").increment();
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                    "Monitor transaction failed: " + error.getClass().getSimpleName());
        }
    }

    private void inspect(Watch watch) {
        if (watch.template() == null) return;
        Instant now = store.db.queryForObject("select clock_timestamp()",java.sql.Timestamp.class).toInstant();
        if (watch.last() != null) {
            var run = store.run(watch.last());
            if (run.status() == Status.RUNNING || run.status() == Status.QUEUED) {
                if (now.isAfter(watch.due())) transition(watch,"OVERDUE");
                return;
            }
            String outcome = QualityGate.passed(run) ? "PASS" : "ALERT";
            if (!"BLOCKED".equals(watch.state()) && !outcome.equals(watch.state())) {
                transition(watch,outcome);
                return;
            }
        }
        if (now.isBefore(watch.due())) return;
        Start spec;
        try {
            spec = validate(watch.actor(),watch.template());
        } catch (ResponseStatusException denied) {
            transition(watch,"BLOCKED");
            return;
        }
        var replay = new Start(spec.dataset(),spec.candidate(),spec.baseline(),UUID.randomUUID(),
                spec.rates(),spec.semantic());
        var run = queue.enqueue(watch.actor(),replay,store.suite(spec.dataset()).cases().size());
        store.db.update("""
                update quality_watch set due=clock_timestamp()+minutes*interval '1 minute',
                last_run=?,state='RUNNING' where tenant=? and revision=?
                """,run.id(),store.tenant,watch.revision());
        event(watch.revision(),"RUNNING",run.id());
    }
}
