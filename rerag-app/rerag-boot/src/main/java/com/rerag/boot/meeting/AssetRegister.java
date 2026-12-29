package com.rerag.boot.meeting;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Versioned, operator-maintained inventory. Only an exact comparison can release a revision. */
@Profile("lab")
@Component
public class AssetRegister {
    public record Asset(@Pattern(regexp="[A-Z0-9-]{3,32}") @NotNull String code,
                        @Positive int version, @NotBlank @Size(max=60) String site,
                        @NotBlank @Size(max=60) String room, @NotBlank @Size(max=60) String model,
                        @NotBlank @Size(max=60) String team, @NotBlank @Size(max=1000) String expected,
                        @NotNull Instant until) {}
    public record Item(Asset asset, String state, String reviewer, String scan, String anchor) {}
    public record Review(String status, String issue, String anchor, int version) {}
    private final JdbcTemplate db;

    AssetRegister(JdbcTemplate db) {
        this.db = db;
        db.execute("""
            create table if not exists meeting_asset (
              code text not null, version int not null, site text not null, room text not null,
              model text not null, team text not null, expected text not null, until_at timestamptz not null,
              author text not null, created timestamptz not null default clock_timestamp(),
              primary key (code,version))
            """);
        db.execute("""
            create table if not exists meeting_check (
              id bigserial primary key, code text not null, version int not null, reviewer text not null,
              state text not null, issue text not null, scan text not null, anchor text not null,
              created timestamptz not null default clock_timestamp(),
              foreign key(code,version) references meeting_asset(code,version))
            """);
        db.execute("create index if not exists meeting_check_lookup on meeting_check(code,version,id desc)");
    }

    private void lock(String code) {
        db.queryForList("select pg_advisory_xact_lock(hashtext(?))", "meeting-asset-" + code);
    }

    @Transactional
    public void publish(Asset asset, String actor) {
        lock(asset.code());
        int previous = db.queryForObject("select coalesce(max(version),0) from meeting_asset where code=?",
                Integer.class, asset.code());
        if (previous + 1 != asset.version()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (!asset.until().isAfter(Instant.now()) || !asset.expected().contains(asset.model())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        db.update("""
            insert into meeting_asset(code,version,site,room,model,team,expected,until_at,author)
            values(?,?,?,?,?,?,?,?,?)
            """, asset.code(), asset.version(), asset.site(), asset.room(), asset.model(), asset.team(),
                asset.expected(), java.sql.Timestamp.from(asset.until()), actor);
    }

    public List<Item> lookup(String code, boolean history) {
        return db.query("""
            with a as (select *,row_number() over(partition by code order by version desc) as pos
                       from meeting_asset where cast(? as text) is null or code=?)
            select a.*,c.state,c.reviewer,c.scan,c.anchor from a
            left join lateral (select * from meeting_check
                where code=a.code and version=a.version order by id desc limit 1) c on true
            where ? or a.pos=1 order by a.code,a.version desc
            """, (rs,n) -> {
            var asset = new Asset(rs.getString("code"),rs.getInt("version"),rs.getString("site"),
                    rs.getString("room"),rs.getString("model"),rs.getString("team"),rs.getString("expected"),
                    rs.getTimestamp("until_at").toInstant());
            String state = rs.getString("state");
            if (rs.getInt("pos") > 1) state = "RETIRED";
            else if (!asset.until().isAfter(Instant.now())) state = "EXPIRED";
            return new Item(asset, state == null ? "PENDING" : state,
                    rs.getString("reviewer"),rs.getString("scan"),rs.getString("anchor"));
        },code,code,history);
    }

    Item current(String code, int version) {
        lock(code);
        return lookup(code,false).stream().filter(i -> i.asset().version()==version)
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
    }

    static String issue(Asset asset, String text) {
        if (!asset.until().isAfter(Instant.now())) return "EXPIRED";
        String normalized = text.strip().replaceAll("[ \\t]+", " ");
        if (!normalized.contains(asset.model())) return "MODEL_MISMATCH";
        // Whitespace between words may vary, but never join adjacent digits, reorder lines or merge names.
        if (!normalized.equals(asset.expected().strip().replaceAll("[ \\t]+", " "))) return "FIELD_MISMATCH";
        return "";
    }

    @Transactional
    public Review review(String actor, String code, int version, String text, String anchor) {
        var item = current(code,version);
        String issue = issue(item.asset(),text);
        String state = issue.isEmpty() ? "READY" : "HOLD";
        db.update("""
                insert into meeting_check(code,version,reviewer,state,issue,scan,anchor)
                values(?,?,?,?,?,?,?)
                """,code,version,actor,state,issue,text,anchor);
        return new Review(state,issue,anchor,version);
    }
}
