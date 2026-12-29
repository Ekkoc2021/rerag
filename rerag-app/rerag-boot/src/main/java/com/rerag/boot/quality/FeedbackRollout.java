package com.rerag.boot.quality;

import com.rerag.boot.governance.AgentRegistry;
import com.rerag.boot.quality.Quality.*;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static com.rerag.boot.quality.QualityStore.require;
import static org.springframework.http.HttpStatus.*;

/** Opt-in traffic lane. Neither arm can activate a draft or change the global default. */
@Component
@Profile("lab")
public final class FeedbackRollout {
    public record Change(@NotNull UUID run, @PositiveOrZero int previous, @Min(0) @Max(100) int percent,
                         @NotBlank @Size(max=240) String reason) {}
    public record Release(int revision, UUID run, UUID dataset, String baseline, String candidate,
                          int percent, String actor, String reason, Instant created) {}
    public record Route(String ref,int revision,String arm) {}

    private final QualityStore store;
    private final FeedbackLedger ledger;
    private final AgentRegistry agents;
    private final QualityGate gate;
    private final ObjectMapper json;

    FeedbackRollout(QualityStore store, FeedbackLedger ledger, AgentRegistry agents, QualityGate gate, ObjectMapper json) {
        this.store=store;
        this.ledger=ledger;
        this.agents=agents;
        this.gate=gate;
        this.json=json;
        store.db.execute("""
            create table if not exists feedback_rollout(
                tenant text not null, revision int not null, payload jsonb not null, primary key(tenant,revision))
            """);
    }

    List<Release> history(int limit) {
        return store.db.query("select payload from feedback_rollout where tenant=? order by revision desc limit ?",
                (rs,n)->json.readValue(rs.getString(1),Release.class),store.tenant,limit);
    }

    static boolean eligible(Run r) {
        return QualityGate.passed(r) && r.baseline()!=null && r.summary().baseline()!=null
                && r.summary().regressions().isEmpty() && r.summary().candidate().errors()==0
                && r.summary().candidate().degraded()==0 && r.summary().baseline().errors()==0;
    }

    private void verify(Run r) {
        require(eligible(r) && ledger.current(r.dataset()),PRECONDITION_FAILED);
        var comparison=new Gate("",r.dataset(),r.baseline(),0,"","",Instant.EPOCH,false);
        var latest=store.latest(r.candidate(),comparison);
        require(!latest.isEmpty() && latest.getFirst().id().equals(r.id()),PRECONDITION_FAILED);
        agents.resolve(r.candidate());
        gate.requireEligible(r.candidate());
    }

    Release change(String actor,QualityAccess.Scope scope,Change change) {
        return store.write(()->{
            var prior=history(1);
            int revision=prior.isEmpty()?0:prior.getFirst().revision();
            require(revision==change.previous(),CONFLICT);
            var run=store.run(change.run());
            scope.require(run,store.suite(run.dataset()).dataset());
            require(run.baseline()!=null,BAD_REQUEST);
            agents.resolve(run.baseline());
            if (change.percent()==0) {
                // Rollback never depends on the health, freshness or availability of the candidate.
                require(!prior.isEmpty() && prior.getFirst().run().equals(change.run()),CONFLICT);
            } else {
                verify(run);
                if (change.percent()==100) require(!prior.isEmpty() && prior.getFirst().run().equals(run.id())
                        && prior.getFirst().percent()>0 && prior.getFirst().percent()<100,CONFLICT);
            }
            var next=new Release(revision+1,run.id(),run.dataset(),run.baseline(),run.candidate(),
                    change.percent(),actor,FeedbackSamples.safe(change.reason()),Instant.now());
            store.db.update("insert into feedback_rollout values(?,?,?::jsonb)",store.tenant,revision+1,store.encode(next));
            return next;
        });
    }

    static int bucket(String tenant,String actor) {
        return Math.floorMod(Objects.hash(tenant, actor.strip()),100);
    }

    public Route route(String actor) {
        var list=history(1);
        require(!list.isEmpty(),CONFLICT);
        Release rule=list.getFirst();
        if (bucket(store.tenant,actor)<rule.percent()) {
            try {
                store.write(()->{verify(store.run(rule.run()));return true;});
                return new Route(rule.candidate(),rule.revision(),"candidate");
            } catch (ResponseStatusException blocked) {
                return new Route(rule.baseline(),rule.revision(),"fallback");
            }
        }
        return new Route(rule.baseline(),rule.revision(),"baseline");
    }
}
