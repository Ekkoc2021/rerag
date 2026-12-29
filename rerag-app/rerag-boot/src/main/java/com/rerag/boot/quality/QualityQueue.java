package com.rerag.boot.quality;

import com.rerag.boot.quality.Quality.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Checkpoint after each side of a pair. No transaction is open while the model runs. */
@Component
@Profile("lab")
final class QualityQueue {
    private final QualityStore store;

    private final FeedbackLedger ledger;

    QualityQueue(QualityStore store, FeedbackLedger ledger) {
        this.store = store;
        this.ledger = ledger;
    }

    Run enqueue(String actor, Start spec, int size) {
        return store.write(() -> {
            var existing = store.db.query("""
                    select id,spec=?::jsonb from quality_run where tenant=? and actor=? and request_id=?
                    """, (rs,n) -> {
                QualityStore.require(rs.getBoolean(2), HttpStatus.CONFLICT);
                return rs.getObject(1,UUID.class);
            }, store.encode(spec),store.tenant,actor,spec.requestId());
            if (!existing.isEmpty()) return store.run(existing.getFirst());
            QualityStore.require(ledger.allowedForEvaluation(spec.dataset()), HttpStatus.PRECONDITION_FAILED);
            int pending = store.db.queryForObject("""
                    select count(*) from quality_run where tenant=? and state in ('RUNNING','QUEUED')
                    """, Integer.class,store.tenant);
            QualityStore.require(pending < 8, HttpStatus.TOO_MANY_REQUESTS);
            UUID id = UUID.randomUUID();
            store.db.update("""
                    insert into quality_run(tenant,id,dataset,actor,request_id,spec,candidate,baseline,epoch,pipeline,total)
                    values(?,?,?,?,?,?::jsonb,?,?,?,?,?)
                    """,store.tenant,id,spec.dataset(),actor,spec.requestId(),store.encode(spec),spec.candidate(),
                    spec.baseline(),store.epoch(),store.pipeline(),size * (spec.baseline()==null ? 1 : 2));
            return store.run(id);
        });
    }

    Optional<Claim> claim() {
        UUID lease = UUID.randomUUID();
        List<UUID> ids = store.db.query("""
                with next as (
                    select tenant,id from quality_run where tenant=? and
                    (state='QUEUED' or (state='RUNNING' and expires<clock_timestamp()))
                    order by created limit 1 for update skip locked
                )
                update quality_run r set state='RUNNING',lease=?,expires=clock_timestamp()+interval '6 minutes',
                    attempts=attempts+1 from next where r.id=next.id and r.tenant=next.tenant
                returning r.id
                """,(rs,n) -> rs.getObject(1,UUID.class),store.tenant,lease);
        if (ids.isEmpty()) return Optional.empty();
        var run = store.run(ids.getFirst());
        var ticket = new Claim(run, lease);
        int attempts = store.db.queryForObject("select attempts from quality_run where tenant=? and id=?",
                Integer.class,store.tenant,run.id());
        if (attempts <= 3) return Optional.of(ticket);
        fail(ticket,"LEASE_EXHAUSTED");
        return Optional.empty();
    }

    void checkpoint(Claim ticket, Suite suite, Result result) {
        store.write(() -> {
            var run = ticket.run();
            boolean last = run.done() + 1 == run.total();
            int changed = store.db.update("""
                    update quality_run set state=?,done=done+1,attempts=0,lease=null,expires=null
                    where tenant=? and id=? and lease=? and state='RUNNING' and done=?
                    """,last ? "COMPLETE" : "QUEUED",store.tenant,run.id(),ticket.lease(),run.done());
            if (changed == 0) return false; // Superseded lease or a cancellation while the call was in flight.
            store.db.update("""
                    insert into quality_result(tenant,run,position,payload) values(?,?,?,?::jsonb)
                    """,store.tenant,run.id(),run.done(),store.encode(result));
            if (last) {
                var spec = store.spec(run.id());
                Summary summary = QualityScoring.summarize(suite,run.candidate(),run.baseline(),
                        store.results(run.id()),spec.rates(),Boolean.TRUE.equals(spec.semantic()));
                store.db.update("update quality_run set summary=?::jsonb where tenant=? and id=?",
                        store.encode(summary),store.tenant,run.id());
            }
            return true;
        });
    }

    void fail(Claim ticket, String code) {
        store.db.update("""
                update quality_run set state='FAILED',failure=?,lease=null,expires=null
                where tenant=? and id=? and lease=? and state='RUNNING'
                """,code,store.tenant,ticket.run().id(),ticket.lease());
    }

    Run cancel(UUID id) {
        return store.write(() -> {
            int changed = store.db.update("""
                    update quality_run set state='CANCELLED',lease=null,expires=null
                    where tenant=? and id=? and state in ('QUEUED','RUNNING')
                    """,store.tenant,id);
            QualityStore.require(changed == 1,HttpStatus.CONFLICT);
            return store.run(id);
        });
    }
}
