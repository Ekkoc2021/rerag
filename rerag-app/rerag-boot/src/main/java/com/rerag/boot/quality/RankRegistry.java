package com.rerag.boot.quality;

import com.rerag.boot.quality.RankTrainer.Report;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;
import static org.springframework.http.HttpStatus.*;
import static com.rerag.boot.quality.QualityStore.require;

/** Tenant-local registry. A withdrawn training set disarms the model on the next request. */
@Component
@Profile("lab")
public final class RankRegistry {
    private final QualityStore store;
    private final FeedbackLedger ledger;
    private final QualityAccess access;
    private final ObjectMapper json;
    private static final String PIN=RankRegistry.class.getName();
    private final LongAdder shadows=new LongAdder(), served=new LongAdder(),
            changes=new LongAdder(), unavailable=new LongAdder();

    record Entry(UUID id, UUID dataset, Report report, int ceiling, boolean current) {}
    record Release(int revision, UUID id, int percent) {}
    record Board(Release release, List<Entry> models, long shadows, long served, long changed, long unavailable) {}

    public record Arm(int revision, String name, RankTrainer.Model model) {
        public boolean enabled() { return model!=null; }
        public boolean active() { return enabled() && !name.equals("SHADOW"); }
        public String key() { return revision+"-"+name; }
        public double adjustment(String q,String text) {
            return enabled() ? model.adjustment(q,text) : 0;
        }
    }
    public static final Arm OFF = new Arm(0,"OFF",null);

    RankRegistry(QualityStore store, FeedbackLedger ledger, QualityAccess access, ObjectMapper json) {
        this.store=store;
        this.ledger=ledger;
        this.access=access;
        this.json=json;
        store.write(() -> {
            store.db.execute("""
                    create table if not exists feedback_rank_models(
                        tenant text not null, id uuid not null, dataset uuid not null, actor text not null,
                        created timestamptz default clock_timestamp(), payload jsonb not null,
                        primary key(tenant,id), unique(tenant,dataset),
                        foreign key(tenant,dataset) references feedback_version(tenant,dataset))
                    """);
            store.db.execute("""
                    create table if not exists feedback_rank_releases(
                        tenant text not null, revision int not null, id uuid, percent int not null,
                        actor text not null, created timestamptz default clock_timestamp(),
                        primary key(tenant,revision), check(percent between 0 and 10),
                        foreign key(tenant,id) references feedback_rank_models(tenant,id))
                    """);
            return true;
        });
    }

    private Release latest() {
        return store.db.query("""
                select revision,id,percent from feedback_rank_releases
                where tenant=? order by revision desc limit 1
                """,(rs,n)->new Release(rs.getInt(1),rs.getObject(2,UUID.class),rs.getInt(3)),store.tenant)
                .stream().findFirst().orElse(new Release(0,null,0));
    }

    private List<Entry> load(UUID id) {
        return store.db.query("""
                select id,dataset,payload from feedback_rank_models where tenant=? and (?::uuid is null or id=?)
                order by created desc
                """,(rs,n)->{
            var report=json.readValue(rs.getString(3),Report.class);
            return new Entry(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),report,report.ceiling(),true);
        },store.tenant,id,id);
    }

    private Entry entry(UUID id) {
        return load(id).stream().findFirst().orElseThrow(()->
                new org.springframework.web.server.ResponseStatusException(NOT_FOUND));
    }

    private QualityAccess.Scope manager(String actor) {
        var scope=access.scope(actor);
        require(scope.spaces().contains("course"),FORBIDDEN);
        return scope;
    }

    Board board(String actor) {
        var scope=manager(actor);
        var visible=store.datasets().stream().filter(scope::sees).map(Quality.Dataset::id).toList();
        var retired=ledger.retired();
        var entries=load(null).stream().filter(e->visible.contains(e.dataset()))
                .map(e->new Entry(e.id(),e.dataset(),e.report(),e.ceiling(),!retired.contains(e.dataset()))).toList();
        return new Board(latest(),entries,shadows.sum(),served.sum(),changes.sum(),unavailable.sum());
    }

    private List<RankTrainer.Example> training(QualityAccess.Scope scope, UUID dataset) {
        var version=store.suite(dataset).dataset();
        scope.require(version);
        require(version.spaces().equals(Set.of("course")) && ledger.current(dataset),CONFLICT);
        return ledger.samples(scope,ledger.versions().get(dataset)).stream()
                .filter(s -> s.example().refuse()==null && !s.positive().isEmpty() && !s.negative().isEmpty())
                .map(s -> new RankTrainer.Example(s.example().question(),s.positive().getFirst(),s.negative().getFirst()))
                .toList();
    }

    Entry train(String actor, UUID dataset) {
        var scope=manager(actor);
        var rows=store.write(()->training(scope,dataset));
        // Leave the DB connection and tenant-wide write lock free during training.
        var result=RankTrainer.train(rows);
        return store.write(()->{
            require(rows.equals(training(manager(actor),dataset)),CONFLICT);
            store.db.update("""
                    insert into feedback_rank_models(tenant,id,dataset,actor,payload)
                    values(?,?,?,?,?::jsonb) on conflict(tenant,dataset) do nothing
                    """,store.tenant,UUID.randomUUID(),dataset,actor,store.encode(result));
            return load(null).stream().filter(m->m.dataset().equals(dataset)).findFirst().orElseThrow();
        });
    }

    Release rollout(String actor, int previous, UUID id, int percent) {
        var scope=manager(actor);
        return store.write(()->{
            var current=latest();
            require(current.revision()==previous,CONFLICT);
            if (percent>0) require(id!=null && id.equals(current.id()) && current.percent()==0,CONFLICT);
            if (id!=null) {
                var model=entry(id);
                scope.require(store.suite(model.dataset()).dataset());
                require(ledger.current(model.dataset()) && percent<=model.ceiling(),CONFLICT);
            } else require(percent==0,BAD_REQUEST);
            store.db.update("""
                    insert into feedback_rank_releases(tenant,revision,id,percent,actor) values(?,?,?,?,?)
                    """,store.tenant,previous+1,id,percent,actor);
            return new Release(previous+1,id,percent);
        });
    }

    private Arm resolve(jakarta.servlet.http.HttpServletRequest request) {
        String path=request.getRequestURI();
        if (!path.endsWith("/answers") && !path.endsWith("/answers/stream")) return OFF;
        String actor=request.getHeader("X-User-Id");
        if (actor==null) return OFF;
        var release=latest();
        if (release.id()==null) return OFF;
        var model=entry(release.id());
        if (!ledger.current(model.dataset()) || release.percent()>model.ceiling()) return OFF;
        String arm=FeedbackRollout.bucket(store.tenant,actor)<release.percent() ? "CANARY" : "SHADOW";
        if ("1".equals(request.getHeader("X-Rerag-Rank-Preview"))) {
            manager(actor).require(store.suite(model.dataset()).dataset());
            arm="PREVIEW";
        }
        return new Arm(release.revision(),arm,model.report().weights());
    }

    public Arm current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return OFF;
        var request=attributes.getRequest();
        if (request.getAttribute(PIN) instanceof Arm pinned) return pinned;
        Arm result;
        try {
            result=resolve(request);
        } catch (DataAccessException unavailableModel) {
            unavailable.increment();
            result=OFF;
        }
        request.setAttribute(PIN,result);
        return result;
    }

    public void observe(Arm arm, boolean changed) {
        if (arm.active()) served.increment();
        else shadows.increment();
        if (changed) changes.increment();
    }
}
