package com.rerag.boot.graph;

import com.rerag.boot.graph.RelationExtractor.Link;
import com.rerag.service.cache.KnowledgeEpoch;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** One tenant per database, as for the rest of lab. Replace a complete document atomically. */
@Component
@Profile("lab")
public class GraphProjection {
    // Each lab search rehydrates visible sources before partitioning. Bound the total work.
    private static final int MAX_RELATIONS = 5000;
    public record Source(String space, String document, long version, int relations, String extractor,
                         String actor, long revision) {}
    record Projection(long version, List<Link> links) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final KnowledgeEpoch epoch;

    public GraphProjection(JdbcTemplate db, ObjectMapper json, KnowledgeEpoch epoch) {
        this.db = db;
        this.json = json;
        this.epoch = epoch;
        db.execute("""
                create table if not exists graph_clock(
                    singleton boolean primary key check(singleton), revision bigint not null)
                """);
        db.update("insert into graph_clock values(true,0) on conflict do nothing");
        db.execute("""
                create table if not exists graph_projection(
                    space text not null, document text not null, version bigint not null,
                    links jsonb not null, extractor text not null, actor text not null,
                    revision bigint not null, primary key(space,document))
                """);
    }

    public long revision() {
        return db.queryForObject("select revision from graph_clock", Long.class);
    }

    List<Source> list(Set<String> spaces) {
        return db.query("""
                select space,document,version,jsonb_array_length(links),extractor,actor,revision
                from graph_projection where space = any(?) order by revision desc
                """, (rs, n) -> new Source(rs.getString(1), rs.getString(2), rs.getLong(3),
                rs.getInt(4), rs.getString(5), rs.getString(6), rs.getLong(7)), (Object) spaces.toArray(String[]::new));
    }

    List<Projection> read(Set<String> spaces, String document) {
        return db.query("""
                select version,links::text from graph_projection
                where space = any(?) and (cast(? as text) is null or document = ?) order by space,document
                """, (rs, n) -> new Projection(rs.getLong(1),
                List.of(json.readValue(rs.getString(2), Link[].class))),
                spaces.toArray(String[]::new), document, document);
    }

    @Transactional
    public long replace(Source source, List<Link> links, long generation) {
        long next = advance(source.revision());
        if (epoch.current() != generation) throw new ResponseStatusException(HttpStatus.CONFLICT);
        long other = db.queryForObject("""
                select coalesce(sum(jsonb_array_length(links)),0) from graph_projection
                where not (space=? and document=?)
                """, Long.class, source.space(), source.document());
        if (other + links.size() > MAX_RELATIONS) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Graph capacity exceeded");
        }
        db.update("""
                insert into graph_projection(space,document,version,links,extractor,actor,revision)
                values(?,?,?,?::jsonb,?,?,?) on conflict(space,document) do update set
                version=excluded.version,links=excluded.links,extractor=excluded.extractor,
                actor=excluded.actor,revision=excluded.revision
                """, source.space(), source.document(), source.version(), json.writeValueAsString(links),
                source.extractor(), source.actor(), next);
        return next;
    }

    @Transactional
    public long remove(String space, String document, long version, long revision) {
        long next = advance(revision);
        if (db.update("delete from graph_projection where space=? and document=? and version=?",
                space, document, version) != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return next;
    }

    private long advance(long revision) {
        if (db.update("update graph_clock set revision=revision+1 where revision=?", revision) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Graph changed, refresh first");
        }
        return revision + 1;
    }
}
