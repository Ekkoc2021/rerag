package com.rerag.boot.quality;

import static com.rerag.boot.quality.QualityStore.require;

import com.rerag.boot.governance.PublicationGuard;
import com.rerag.boot.quality.Quality.*;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** A policy pins a dataset revision and an optional exact comparison version. No browser verdict is trusted. */
@Component
@Profile("lab")
final class QualityGate implements PublicationGuard {
    private final QualityStore store;

    private final FeedbackLedger ledger;

    QualityGate(QualityStore store, FeedbackLedger ledger) {
        this.store = store;
        this.ledger = ledger;
    }

    private Gate current(String agent) {
        return store.gates(false).stream().filter(g -> agent.equals(g.agent())).findFirst().orElse(null);
    }

    Gate configure(String actor, GateChange command) {
        return store.write(() -> {
            Gate old = current(command.agent());
            int previous = old == null ? 0 : old.revision();
            require(previous == command.previous(),HttpStatus.CONFLICT);
            require(command.dataset() != null || old != null && old.dataset() != null,HttpStatus.BAD_REQUEST);
            var gate = new Gate(command.agent(),command.dataset(),command.baseline(),previous+1,
                    command.reason(),actor,Instant.now(),command.semantic());
            store.db.update("insert into quality_gate(tenant,agent,revision,payload) values(?,?,?,?::jsonb)",
                    store.tenant,gate.agent(),gate.revision(),store.encode(gate));
            return gate;
        });
    }

    static boolean passed(Run run) {
        return run.status() == Status.COMPLETE && run.summary() != null && !run.stale()
                && run.done() == run.total() && run.issues() == 0 && run.summary().blockers().isEmpty();
    }

    @Override public void requireEligible(String ref) {
        store.lock();
        var gate = current(ref.split("@",2)[0]);
        if (gate == null || gate.dataset() == null) return;
        require(ledger.allowedForEvaluation(gate.dataset()), HttpStatus.PRECONDITION_FAILED);
        var reports = store.latest(ref,gate);
        require(!reports.isEmpty() && passed(reports.getFirst()), HttpStatus.PRECONDITION_FAILED);
        if (Boolean.TRUE.equals(gate.semantic())) {
            var score = reports.getFirst().summary().candidate();
            require(score.semantic() != null && score.semantic().judged() == score.count(),
                    HttpStatus.PRECONDITION_FAILED);
        }
    }
}
