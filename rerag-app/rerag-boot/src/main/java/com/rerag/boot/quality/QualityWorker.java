package com.rerag.boot.quality;

import com.rerag.boot.api.AnswerRequest;
import com.rerag.boot.api.AnswerRequestMapper;
import com.rerag.boot.api.ManagedPipeline;
import com.rerag.boot.api.ModelControl;
import com.rerag.boot.governance.AgentRegistry;
import com.rerag.boot.quality.Quality.*;
import jakarta.annotation.PreDestroy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("lab")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name="rerag.quality.workers", havingValue="true", matchIfMissing=true)
final class QualityWorker {
    @org.springframework.beans.factory.annotation.Value("${rerag.role:combined}")
    private String role = "combined";
    private final ExecutorService executor = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("quality-run").factory());
    private final AtomicBoolean busy = new AtomicBoolean();
    private final QualityStore store;
    private final QualityQueue queue;
    private final QualityAccess access;
    private final AgentRegistry agents;
    private final ManagedPipeline pipeline;
    private final AnswerRequestMapper mapper;
    private final SemanticJudge judge;

    QualityWorker(QualityStore store, QualityQueue queue, QualityAccess access, AgentRegistry agents,
                  ManagedPipeline pipeline, AnswerRequestMapper mapper, SemanticJudge judge) {
        this.judge = judge;
        this.store = store;
        this.queue = queue;
        this.access = access;
        this.agents = agents;
        this.pipeline = pipeline;
        this.mapper = mapper;
    }

    @Scheduled(fixedDelay=750, initialDelay=5000)
    void poll() {
        if ("api".equals(role)) return;
        if (!busy.compareAndSet(false,true)) return;
        executor.execute(() -> {
            try {
                queue.claim().ifPresent(this::execute);
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Quality worker error: " + failure.getClass().getSimpleName());
            } finally {
                busy.set(false);
            }
        });
    }

    @PreDestroy void close() { executor.shutdownNow(); }

    private void execute(Claim claim) {
        Run run = claim.run();
        if (run.stale()) {
            queue.fail(claim,"STALE");
            return;
        }
        try {
            Suite suite = store.suite(run.dataset());
            access.scope(run.actor()).require(run,suite.dataset());
            int width = run.baseline() == null ? 1 : 2;
            Example example = suite.cases().get(run.done()/width);
            String ref = run.done()%width == 0 ? run.candidate() : run.baseline();
            var binding = agents.evaluationBinding(ref);
            var request = mapper.toReasoningRequest(new AnswerRequest(example.question(), example.dimensions(),
                    example.asOf() == null ? run.created().toString() : example.asOf()), example.grantedSpaces());
            var meter = new Meter();
            boolean semantic = Boolean.TRUE.equals(store.spec(run.id()).semantic());
            long start = System.nanoTime();
            Result result;
            if (com.rerag.boot.telecom.TicketTool.requested(request.question())) {
                result = QualityScoring.error(example, ref, elapsed(start), meter.snapshot(), "LIVE_STATUS_RESTRICTED");
            } else try {
                var trial = pipeline.evaluate(request, binding, meter);
                result = QualityScoring.evaluate(example,ref,trial.result(),trial.ranking(),meter.snapshot(),
                        elapsed(start),trial.steps());
                if (semantic) result = result.withJudgment(judge.grade(example,trial.result(),result.usage()));
            } catch (RuntimeException failure) {
                result = QualityScoring.error(example,ref,elapsed(start),meter.snapshot(),"PIPELINE_FAILURE");
            }
            access.scope(run.actor()).require(run,suite.dataset());
            if (run.epoch() != store.epoch()) queue.fail(claim,"STALE");
            else queue.checkpoint(claim,suite,result);
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            queue.fail(claim,"ACCESS_OR_MODEL_CHANGED");
        } catch (RuntimeException failure) {
            queue.fail(claim,"WORKER_FAILURE");
            throw failure;
        }
    }

    private static long elapsed(long start) { return (System.nanoTime() - start) / 1_000_000; }

    /** Explicit observer shared by this trial's adapters, even if graph nodes run on another thread. */
    static final class Meter implements ModelControl.Observer {
        private final Map<String, Usage> values = new HashMap<>();

        @Override public synchronized void invoked(String model, Integer input, Integer output) {
            var old = values.getOrDefault(model,new Usage(0,0,0,0));
            boolean unknown = input == null || output == null || input <= 0 || output < 0;
            values.put(model,new Usage(old.calls()+1,old.input()+(input == null ? 0 : Math.max(0,input)),
                    old.output()+(output == null ? 0 : Math.max(0,output)),old.unknown()+(unknown ? 1 : 0)));
        }

        synchronized Map<String, Usage> snapshot() { return Map.copyOf(values); }
    }
}
