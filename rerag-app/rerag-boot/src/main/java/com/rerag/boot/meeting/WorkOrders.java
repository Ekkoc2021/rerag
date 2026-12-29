package com.rerag.boot.meeting;

import com.rerag.boot.api.DocumentCatalogService;
import com.rerag.boot.api.DocumentUploadRequest;
import com.rerag.boot.api.DocumentUploadResponse;
import com.rerag.boot.iam.TenantDirectory;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

/** Isolated lab work orders. No external dispatch. The client never supplies a team, user or state. */
@RestController
@RequestMapping("/api/v1/meeting/orders")
@Profile("lab")
public class WorkOrders {
    enum Symptom { NO_SIGNAL, DARK, FLICKER }
    enum Fix { CABLE, SWITCH, SPARE }
    enum State { DRAFT, SUBMITTED, ACCEPTED, RESOLVED, REVIEWED }
    enum Action { CONFIRM, ACCEPT, RESOLVE, REVIEW, REOPEN }
    public record Draft(@NotNull UUID trace, @NotNull @Pattern(regexp="[A-Z0-9-]{3,32}") String code,
                        @NotNull Symptom symptom) {}
    public record Command(@NotNull UUID request, @NotNull UUID ticket, @NotNull Action action,
                          @Positive int revision, Fix fix) {}
    public record Location(String code, String site, String room) {}
    public record Ticket(UUID id, String code, int assetVersion, UUID basis, String site, String room, Symptom symptom, State state,
                         int revision, String team, String fix, Instant created, boolean mine) {}

    private final JdbcTemplate db;
    private final TenantDirectory users;
    private final AssetRegister assets;
    private final MeetingJournal journal;
    private final DocumentCatalogService documents;

    private final String validFrom;
    private final String validUntil;

    WorkOrders(JdbcTemplate db, TenantDirectory users, AssetRegister assets, MeetingJournal journal,
               DocumentCatalogService documents,
               @Value("${rerag.meeting.experience-start:2033-01-01T00:00:00Z}") String validFrom,
               @Value("${rerag.meeting.experience-end:2033-07-01T00:00:00Z}") String validUntil) {
        this.validFrom=validFrom;
        this.validUntil=validUntil;
        this.db=db;
        this.users=users;
        this.assets=assets;
        this.journal=journal;
        this.documents=documents;
        db.execute("""
            create table if not exists meeting_order(
                id uuid primary key, trace uuid unique not null references meeting_journal(trace),
                requester text not null, code text not null, asset_version int not null, symptom text not null,
                state text not null, revision int not null, fix text, created timestamptz default clock_timestamp(),
                foreign key(code,asset_version) references meeting_asset(code,version))
            """);
        db.execute("""
            create table if not exists meeting_action(
                request uuid primary key, ticket uuid not null references meeting_order(id),
                actor text not null, action text not null, revision int not null, fix text,
                created timestamptz default clock_timestamp(), unique(ticket, revision))
            """);
    }

    private boolean staff(String actor) {
        return users.current(actor).access().spaces().contains("staff");
    }

    private boolean desk(String actor) {
        return users.current(actor).access().spaces().containsAll(List.of("care","retail"));
    }

    @GetMapping("/locations")
    public List<Location> places() {
        return assets.lookup(null,false).stream().map(AssetRegister.Item::asset)
                .map(a -> new Location(a.code(),a.site(),a.room())).toList();
    }

    @GetMapping
    public List<Ticket> list(@RequestHeader("X-User-Id") String actor, @RequestParam(required=false) UUID id) {
        boolean internal=staff(actor);
        return db.query("""
                select o.*, a.room, a.site, a.team from meeting_order o
                join meeting_asset a on a.code=o.code and a.version=o.asset_version
                where (o.requester=? or (? and o.state<>'DRAFT')) and (cast(? as uuid) is null or o.id=?)
                  and o.created>? order by o.created desc limit 60
                """, (rs,n) -> new Ticket(rs.getObject("id",UUID.class),rs.getString("code"),
                rs.getInt("asset_version"),actor.equals(rs.getString("requester")) ? rs.getObject("trace",UUID.class) : null,
                rs.getString("site"),rs.getString("room"),
                Symptom.valueOf(rs.getString("symptom")),State.valueOf(rs.getString("state")),
                rs.getInt("revision"), internal ? rs.getString("team") : null,rs.getString("fix"),
                rs.getTimestamp("created").toInstant(),actor.equals(rs.getString("requester"))),
                actor,internal,id,id,java.sql.Timestamp.from(users.current(actor).access().historyAfter()));
    }

    private Ticket visible(String actor, UUID id) {
        return list(actor,id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    @PostMapping
    @Transactional
    public Ticket draft(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Draft request) {
        journal.source(actor,request.trace());
        var decisions = db.queryForList("""
                select decision from meeting_journal where actor=? and trace=? for update
                """,String.class,actor,request.trace());
        if (!decisions.contains("HANDOFF")) throw new ResponseStatusException(CONFLICT);
        var previous = db.queryForList("select id from meeting_order where trace=?",UUID.class,request.trace());
        if (!previous.isEmpty()) {
            Ticket current=visible(actor,previous.getFirst());
            if (current.symptom()!=request.symptom() || !request.code().equals(
                    db.queryForObject("select code from meeting_order where id=?",String.class,current.id()))) {
                throw new ResponseStatusException(CONFLICT);
            }
            return current;
        }
        var asset = assets.lookup(request.code(),false).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (!asset.state().equals("READY")) throw new ResponseStatusException(CONFLICT);
        UUID id=UUID.randomUUID();
        db.update("""
                insert into meeting_order(id,trace,requester,code,asset_version,symptom,state,revision)
                values(?,?,?,?,?,?,'DRAFT',1)
                """,id,request.trace(),actor,request.code(),asset.asset().version(),request.symptom().name());
        return visible(actor,id);
    }

    static State next(State from, Action action, Fix fix) {
        if ((action==Action.RESOLVE)!=(fix!=null)) throw new ResponseStatusException(BAD_REQUEST);
        if (from==State.DRAFT && action==Action.CONFIRM) return State.SUBMITTED;
        if (from==State.SUBMITTED && action==Action.ACCEPT) return State.ACCEPTED;
        if (from==State.ACCEPTED && action==Action.RESOLVE) return State.RESOLVED;
        if (from==State.RESOLVED && action==Action.REVIEW) return State.REVIEWED;
        if (from==State.RESOLVED && action==Action.REOPEN) return State.SUBMITTED;
        throw new ResponseStatusException(CONFLICT);
    }

    @PostMapping("/change")
    @Transactional
    public Ticket change(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Command input) {
        db.queryForList("select pg_advisory_xact_lock(hashtext(?))",input.request().toString());
        var locked=db.queryForList("select code,asset_version from meeting_order where id=? for update",input.ticket());
        Ticket ticket=visible(actor,input.ticket());
        boolean ownStep = switch (input.action()) {
            case CONFIRM, REVIEW, REOPEN -> true;
            default -> false;
        };
        if (ownStep ? !ticket.mine() || !desk(actor) : !staff(actor) || ticket.mine()) {
            throw new ResponseStatusException(FORBIDDEN);
        }
        String fix=input.fix()==null ? null : input.fix().name();
        var existing=db.queryForList("""
                select actor=? and ticket=? and action=? and revision=? and fix is not distinct from ?::text
                from meeting_action where request=?
                """,Boolean.class,actor,ticket.id(),input.action().name(),input.revision(),fix,input.request());
        if (!existing.isEmpty()) {
            if (!existing.getFirst()) throw new ResponseStatusException(CONFLICT);
            return ticket;
        }
        if (ticket.revision()!=input.revision()) throw new ResponseStatusException(CONFLICT);
        var state=next(ticket.state(),input.action(),input.fix());
        if (state==State.SUBMITTED || state==State.ACCEPTED) {
            var info=locked.getFirst();
            var current=assets.current((String)info.get("code"),(int)info.get("asset_version"));
            if (!current.state().equals("READY")) throw new ResponseStatusException(CONFLICT);
        }
        db.update("insert into meeting_action(request,ticket,actor,action,revision,fix) values(?,?,?,?,?,?)",
                input.request(),ticket.id(),actor,input.action().name(),input.revision(),fix);
        db.update("update meeting_order set revision=revision+1,state=?,fix=? where id=?",
                state.name(),state==State.REVIEWED ? ticket.fix() : fix,ticket.id());
        return visible(actor,ticket.id());
    }

    /** Only closed cases are exportable. No reporter identity, transcript or free text leaves this module. */
    @PostMapping("/experience")
    public DocumentUploadResponse experience(@RequestHeader("X-User-Id") String actor, @RequestParam UUID id) {
        Ticket ticket=visible(actor,id);
        if (ticket.state()!=State.REVIEWED) throw new ResponseStatusException(CONFLICT);
        String title="meeting-exp-"+id;
        String symptom=switch (ticket.symptom()) {
            case NO_SIGNAL -> "无信号"; case DARK -> "黑屏"; case FLICKER -> "闪烁";
        };
        String solution=switch (Fix.valueOf(ticket.fix())) {
            case CABLE -> "复核线缆连接"; case SWITCH -> "切换输入源"; case SPARE -> "借用备用机";
        };
        String text="已复核的历史经验。投影仪"+symptom+"，本次处理为"+solution+"。仅作参考。";
        return documents.upload(actor,"staff",new DocumentUploadRequest(title,title+".md",
                text,null,1L,validFrom,validUntil,"EXPERIENCE","staff",journal.scope()));
    }
}
