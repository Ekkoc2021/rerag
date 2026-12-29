package com.rerag.boot.quality;

import com.rerag.boot.quality.Quality.*;
import com.rerag.boot.graph.GraphProjection;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Durable tenant state. All configuration and gate decisions share a short database lock. */
@Component
@Profile("lab")
final class QualityStore {
    final JdbcTemplate db;
    final String tenant;
    private final String pipeline;
    private final GraphProjection graph;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final KnowledgeEpoch knowledge;

    QualityStore(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json,
                 KnowledgeEpoch knowledge, AnswerCacheProperties cache, GraphProjection graph,
                 @org.springframework.beans.factory.annotation.Value("${rerag.deployment}") String tenant) {
        this.db = db;
        this.tenant = tenant;
        this.json = json;
        this.pipeline = cache.pipelineVersion();
        this.knowledge = knowledge;
        this.graph = graph;
        this.transactions = new TransactionTemplate(manager);
        transactions.executeWithoutResult(status -> initialize());
    }

    private void initialize() {
        db.execute("select pg_advisory_xact_lock(73014001)");
        db.execute("""
                create table if not exists quality_watch(
                    tenant text not null, revision int not null, actor text not null, template uuid,
                    minutes int not null, due timestamptz not null default clock_timestamp(),
                    last_run uuid, state text not null, primary key(tenant,revision))
                """);
        db.execute("""
                create table if not exists quality_event(
                    tenant text not null, revision int not null, seq bigserial, state text not null,
                    run uuid, created timestamptz not null default clock_timestamp(),
                    primary key(tenant,seq))
                """);
        db.execute("""
                create table if not exists quality_dataset(
                    tenant text not null, id uuid not null, family text not null, version int not null,
                    metadata jsonb not null, examples jsonb not null, created timestamptz default clock_timestamp(),
                    primary key(tenant,id), unique(tenant,family,version))
                """);
        db.execute("""
                create table if not exists quality_run(
                    tenant text not null, id uuid not null, dataset uuid not null, actor text not null,
                    request_id uuid not null, spec jsonb not null, candidate text not null, baseline text,
                    epoch bigint not null, pipeline text not null, created timestamptz not null default clock_timestamp(),
                    state text not null default 'QUEUED', done int not null default 0, total int not null,
                    lease uuid, expires timestamptz, attempts int not null default 0, failure text, summary jsonb,
                    primary key(tenant,id), unique(tenant,actor,request_id),
                    foreign key(tenant,dataset) references quality_dataset(tenant,id))
                """);
        db.execute("create index if not exists quality_queue on quality_run(tenant,state,created)");
        db.execute("create index if not exists quality_release on quality_run(tenant,candidate,dataset,created desc)");
        db.execute("""
                create table if not exists quality_result(
                    tenant text not null, run uuid not null, position int not null, payload jsonb not null,
                    primary key(tenant,run,position), foreign key(tenant,run) references quality_run(tenant,id))
                """);
        db.execute("""
                create table if not exists quality_review(
                    tenant text not null, run uuid not null, example text not null, version int not null,
                    verdict text not null, payload jsonb not null, primary key(tenant,run,example,version),
                    foreign key(tenant,run) references quality_run(tenant,id))
                """);
        db.execute("""
                create table if not exists quality_gate(
                    tenant text not null, agent text not null, revision int not null, payload jsonb not null,
                    created timestamptz default clock_timestamp(), primary key(tenant,agent,revision))
                """);
    }

    long epoch() { return knowledge.current(); }

    // A projection can change without publishing a document. Invalidate paired gates together.
    String pipeline() { return pipeline + "/g" + graph.revision(); }
    String encode(Object object) { return json.writeValueAsString(object); }

    void lock() {
        db.query("select pg_advisory_xact_lock(73014,hashtext(?))", rs -> {}, tenant);
    }

    <T> T write(Supplier<T> action) {
        return transactions.execute(status -> {
            lock();
            return action.get();
        });
    }

    static void require(boolean test, HttpStatus status) {
        if (!test) throw new ResponseStatusException(status);
    }

    private static <T> T first(List<T> values) {
        require(!values.isEmpty(), HttpStatus.NOT_FOUND);
        return values.getFirst();
    }

    List<Dataset> datasets() {
        return db.query("select metadata from quality_dataset where tenant=? order by created desc",
                (rs,n) -> json.readValue(rs.getString(1), Dataset.class), tenant);
    }

    Suite suite(UUID id) {
        return first(db.query("select metadata,examples from quality_dataset where tenant=? and id=?",
                (rs,n) -> new Suite(json.readValue(rs.getString(1), Dataset.class),
                        List.of(json.readValue(rs.getString(2), Example[].class))), tenant,id));
    }

    Dataset save(String actor, Draft draft, Set<String> spaces) {
        return write(() -> {
            int previous = db.queryForObject("""
                    select coalesce(max(version),0) from quality_dataset where tenant=? and family=?
                    """, Integer.class, tenant, draft.key());
            require(previous == draft.previous(), HttpStatus.CONFLICT);
            var metadata = new Dataset(UUID.randomUUID(), draft.key(), previous+1, draft.name(), actor,
                    Instant.now(), draft.cases().size(), spaces, draft.rules());
            db.update("""
                    insert into quality_dataset(tenant,id,family,version,metadata,examples)
                    values(?,?,?,?,?::jsonb,?::jsonb)
                    """, tenant,metadata.id(),metadata.key(),metadata.version(),encode(metadata),encode(draft.cases()));
            return metadata;
        });
    }

    private static final String RUNS = """
            select r.*,(select count(*) from quality_review q where q.tenant=r.tenant and q.run=r.id
                and q.verdict='ISSUE' and not exists(select from quality_review n where n.tenant=q.tenant
                and n.run=q.run and n.example=q.example and n.version>q.version)) as issues
            from quality_run r where r.tenant=?
            """;

    private Run map(ResultSet rs, long epoch, String currentPipeline) throws SQLException {
        String summary = rs.getString("summary");
        boolean stale = rs.getLong("epoch") != epoch || !currentPipeline.equals(rs.getString("pipeline"));
        return new Run(rs.getObject("id", UUID.class),rs.getObject("dataset", UUID.class),
                rs.getString("candidate"),rs.getString("baseline"),rs.getString("actor"),
                rs.getTimestamp("created").toInstant(),rs.getLong("epoch"),rs.getString("pipeline"),
                Status.valueOf(rs.getString("state")),rs.getInt("done"),rs.getInt("total"),rs.getString("failure"),
                summary == null ? null : json.readValue(summary,Summary.class),stale,rs.getInt("issues"));
    }

    Run run(UUID id) {
        long epoch = epoch();
        String current = pipeline();
        return first(db.query(RUNS + " and r.id=?", (rs,n) -> map(rs,epoch,current), tenant,id));
    }

    List<Run> recent(long epoch) {
        String current = pipeline();
        return db.query(RUNS + " order by r.created desc limit 100", (rs,n) -> map(rs,epoch,current), tenant);
    }

    List<Run> latest(String ref, Gate gate) {
        long epoch = epoch();
        String current = pipeline();
        return db.query(RUNS + """
                 and r.candidate=? and r.dataset=? and r.baseline is not distinct from ?::text
                 order by r.created desc limit 1
                """, (rs,n) -> map(rs,epoch,current), tenant, ref, gate.dataset(), gate.baseline());
    }

    Map<String, Rate> rates(UUID id) {
        return spec(id).rates();
    }

    Start spec(UUID id) {
        return db.queryForObject("select spec from quality_run where tenant=? and id=?",
                (rs,n) -> json.readValue(rs.getString(1),Start.class),tenant,id);
    }

    List<Result> results(UUID id) {
        return db.query("select payload from quality_result where tenant=? and run=? order by position",
                (rs,n) -> json.readValue(rs.getString(1),Result.class),tenant,id);
    }

    List<Review> reviews(UUID id) {
        return db.query("""
                select payload from quality_review where tenant=? and run=? order by example,version desc
                """, (rs,n) -> json.readValue(rs.getString(1),Review.class),tenant,id);
    }

    List<Gate> gates(boolean history) {
        String query = history
                ? "select payload from quality_gate where tenant=? order by created desc limit 50"
                : "select distinct on(agent) payload from quality_gate where tenant=? order by agent,revision desc";
        return db.query(query, (rs,n) -> json.readValue(rs.getString(1), Gate.class), tenant);
    }
}
