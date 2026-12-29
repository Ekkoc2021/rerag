package com.rerag.boot.quality;

import com.rerag.boot.api.FeedbackSnapshot.*;
import com.rerag.boot.quality.FeedbackSamples.*;
import com.rerag.boot.quality.Quality.Dataset;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import static com.rerag.boot.quality.QualityStore.require;
import static org.springframework.http.HttpStatus.*;

/** Same tenant database as the original trace. Label and release history is append-only. */
@Component
@Profile("lab")
final class FeedbackLedger {
    private final QualityStore store;
    private final ObjectMapper json;

    FeedbackLedger(QualityStore store,ObjectMapper json) {
        this.store=store;
        this.json=json;
        store.db.execute("""
            create table if not exists feedback_reference(
                tenant text not null, trace_id text references answer_trace(trace_id) on delete cascade,
                payload jsonb not null, primary key(tenant,trace_id));
            create table if not exists feedback_label(
                tenant text not null, trace_id text references answer_trace(trace_id) on delete cascade,
                revision int not null, source_time timestamptz not null, actor text not null,
                created timestamptz default clock_timestamp(), label jsonb not null, sample jsonb not null,
                primary key(tenant,trace_id,revision));
            create table if not exists feedback_version(
                tenant text not null, dataset uuid not null, members jsonb not null,
                primary key(tenant,dataset), foreign key(tenant,dataset) references quality_dataset(tenant,id))
            """);
    }

    Item item(QualityAccess.Scope scope, String id, boolean lock) {
        var rows=store.db.query("""
            select t.*,f.positive,f.reason,f.note,f.suggestion,f.reuse,f.updated,s.payload snapshot,
                   r.payload supplement,l.revision,l.label,l.source_time
            from lab_feedback f join answer_trace t using(trace_id)
            left join feedback_snapshot s on s.trace_id=f.trace_id
            left join feedback_reference r on r.trace_id=f.trace_id and r.tenant=?
            left join lateral (select * from feedback_label a where a.tenant=? and a.trace_id=f.trace_id
                               order by revision desc limit 1) l on true
            where f.trace_id=? and t.created_at>? and t.knowledge_spaces::jsonb <@ ?::jsonb
            """ + (lock ? " for update of f" : ""), (rs,n)->{
            Instant source=rs.getTimestamp("updated").toInstant();
            var replay=rs.getString("snapshot")==null ? null : json.readValue(rs.getString("snapshot"),Replay.class);
            var supplement=rs.getString("supplement")==null ? List.<Passage>of()
                    : List.of(json.readValue(rs.getString("supplement"),Passage[].class));
            var label=rs.getTimestamp("source_time")!=null && source.equals(rs.getTimestamp("source_time").toInstant())
                    ? json.readValue(rs.getString("label"),Label.class) : null;
            var dims=new TreeMap<String,String>();
            json.readTree(rs.getString("dimensions")).properties().forEach(p->dims.put(p.getKey(),p.getValue().asString()));
            var hint=FeedbackSamples.diagnose(rs.getBoolean("positive"),rs.getString("reason"),
                    rs.getString("refusal_reason"),rs.getBoolean("degraded"),rs.getBoolean("cached"),replay);
            return new Item(id,source,rs.getString("question"),rs.getString("outcome"),rs.getString("refusal_reason"),
                    rs.getBoolean("cached"),rs.getBoolean("degraded"),rs.getLong("duration_millis"),dims,
                    Set.of(json.readValue(rs.getString("knowledge_spaces"),String[].class)),
                    rs.getTimestamp("as_of").toInstant().toString(),rs.getBoolean("positive"),
                    rs.getString("reason"),rs.getString("note"),rs.getString("suggestion"),rs.getBoolean("reuse"),
                    replay,supplement,rs.getInt("revision"),label,hint);
        },store.tenant,store.tenant,id,Timestamp.from(scope.historyAfter()),store.encode(scope.spaces()));
        require(!rows.isEmpty(),NOT_FOUND);
        return rows.getFirst();
    }

    void supplements(String id,List<Passage> hits) {
        store.db.update("""
            insert into feedback_reference(tenant,trace_id,payload) values(?,?,?::jsonb)
            on conflict(tenant,trace_id) do update set payload=excluded.payload
            """,store.tenant,id,store.encode(hits));
    }

    void record(String actor, Label label, Sample sample) {
        store.db.update("""
            insert into feedback_label(tenant,trace_id,revision,source_time,actor,label,sample)
            values(?,?,?,?,?,?::jsonb,?::jsonb)
            """,store.tenant,label.id(),sample.revision(),Timestamp.from(label.updated()),actor,
                store.encode(label),store.encode(sample));
        store.db.update("""
            update lab_feedback set handled_by=?,handled_at=clock_timestamp(),resolution=? where trace_id=?
            """,actor,label.analysis(),label.id());
    }

    record Approved(String id,int revision,String question,String actor,String cause,Instant created) {}
    List<Approved> approved(QualityAccess.Scope scope) {
        return store.db.query("""
            select l.trace_id,l.revision,l.label->>'question',l.actor,l.label->>'cause',l.created from feedback_label l
            join lab_feedback f using(trace_id) join answer_trace t using(trace_id)
            where l.tenant=? and l.source_time=f.updated and f.reuse and t.created_at>?
            and t.knowledge_spaces::jsonb <@ ?::jsonb
            and not exists(select 1 from feedback_label b where b.tenant=l.tenant
                            and b.trace_id=l.trace_id and b.revision>l.revision)
            order by l.created desc limit 500
            """,(rs,n)->new Approved(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getTimestamp(6).toInstant()),
                store.tenant,Timestamp.from(scope.historyAfter()),store.encode(scope.spaces()));
    }

    record Member(@jakarta.validation.constraints.NotBlank String id,
                  @jakarta.validation.constraints.Positive int revision) {}
    List<Sample> samples(QualityAccess.Scope scope,List<Member> members) {
        var samples=new ArrayList<Sample>();
        for (Member m: members) {
            var matched=store.db.query("""
                select l.sample from feedback_label l join lab_feedback f using(trace_id) join answer_trace t using(trace_id)
                where l.tenant=? and l.trace_id=? and l.revision=? and f.updated=l.source_time and f.reuse
                and t.created_at>? and t.knowledge_spaces::jsonb <@ ?::jsonb
                and not exists(select 1 from feedback_label b where b.tenant=l.tenant
                    and b.trace_id=l.trace_id and b.revision>l.revision) for share of f
                """,(rs,n)->json.readValue(rs.getString(1),Sample.class),store.tenant,m.id(),m.revision(),
                    Timestamp.from(scope.historyAfter()),store.encode(scope.spaces()));
            require(!matched.isEmpty(),CONFLICT);
            samples.add(matched.getFirst());
        }
        return samples;
    }

    void freeze(UUID dataset,List<Member> members) {
        store.db.update("insert into feedback_version(tenant,dataset,members) values(?,?,?::jsonb)",
                store.tenant,dataset,store.encode(members));
    }

    Map<UUID,List<Member>> versions() {
        Map<UUID,List<Member>> result=new HashMap<>();
        store.db.query("select dataset,members from feedback_version where tenant=?",rs->{
            result.put(rs.getObject(1,UUID.class),List.of(json.readValue(rs.getString(2),Member[].class)));
        },store.tenant);
        return result;
    }

    boolean allowedForEvaluation(UUID dataset) {
        boolean linked=Boolean.TRUE.equals(store.db.queryForObject(
                "select exists(select 1 from feedback_version where tenant=? and dataset=?)",
                Boolean.class,store.tenant,dataset));
        return !linked || current(dataset);
    }

    private static final String INVALID = """
            exists(select 1 from jsonb_array_elements(v.members) m
              where not exists(select 1 from feedback_label l join lab_feedback f using(trace_id)
                where l.tenant=v.tenant and l.trace_id=m->>'id' and l.revision=(m->>'revision')::int
                and f.reuse and l.source_time=f.updated
                and not exists(select 1 from feedback_label b where b.tenant=l.tenant
                    and b.trace_id=l.trace_id and b.revision>l.revision)))
            """;

    List<UUID> retired() {
        return store.db.query("select dataset from feedback_version v where v.tenant=? and "+INVALID,
                (rs,n)->rs.getObject(1,UUID.class),store.tenant);
    }

    boolean current(UUID dataset) {
        return Boolean.TRUE.equals(store.db.queryForObject(
                "select exists(select 1 from feedback_version v where v.tenant=? and v.dataset=? and not "+INVALID+")",
                Boolean.class,store.tenant,dataset));
    }
}
