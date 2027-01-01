package com.rerag.boot.api;

import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Global deployment catalogue. A snapshot contains metadata only, never credentials. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.resources.enabled", havingValue="true")
final class ResourceCatalog {
    record Resource(String id, String group, String model, int weight, boolean enabled,
                    int slots, int rpm, long tpm) {}
    record Snapshot(long revision, List<Resource> resources) {}
    record Change(long revision, String id, int weight, int slots, int rpm, long tpm,
                  boolean enabled, boolean remove) {}

    final ResourceVault vault;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    ResourceCatalog(JdbcTemplate db, PlatformTransactionManager manager,
                    @Value("${rerag.resources.directory}") Path directory, ModelAdmission requiredBudget) {
        this.db = db;
        vault = new ResourceVault(directory);
        tx = new TransactionTemplate(manager);
        tx.setTimeout(3);
        db.execute("create table if not exists model_revision (singleton int primary key, revision bigint not null)");
        db.update("insert into model_revision values (1,0) on conflict do nothing");
        db.execute("""
            create table if not exists model_resource (
                id varchar(32) primary key, quota_id varchar(32) not null, model varchar(128) not null,
                weight int not null, enabled boolean not null)
            """);
        db.execute("""
            create table if not exists model_limits (
                quota_id varchar(32) primary key, slots int not null, rpm int not null, tpm bigint not null)
            """);
        db.execute("""
            create table if not exists model_changes (
                revision bigint primary key, actor varchar(64), resource varchar(32), action varchar(24),
                changed timestamp with time zone default current_timestamp)
            """);
    }

    Snapshot snapshot() {
        return db.query("""
                select v.revision, r.id, r.quota_id, r.model, r.weight, r.enabled, l.slots, l.rpm, l.tpm
                from model_revision v left join model_resource r on true
                left join model_limits l on l.quota_id=r.quota_id order by r.id
                """, rs -> {
            if (!rs.next()) throw new IllegalStateException("Missing revision");
            long version = rs.getLong(1);
            var rows = new java.util.ArrayList<Resource>();
            do {
                if (rs.getString(2) != null)
                    rows.add(new Resource(rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getInt(5), rs.getBoolean(6), rs.getInt(7), rs.getInt(8), rs.getLong(9)));
            } while (rs.next());
            return new Snapshot(version, List.copyOf(rows));
        });
    }

    ResourceVault.Target target(Resource row) {
        var target = vault.read(row.id());
        if (!target.group().equals(row.group()) || !target.model().equals(row.model()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Binding changed");
        return target;
    }

    void save(Change change, String actor) {
        if (!ResourceVault.valid(change.id())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var target = change.remove() ? null : vault.read(change.id());
        tx.executeWithoutResult(status -> {
            if (db.update("update model_revision set revision=revision+1 where singleton=1 and revision=?",
                    change.revision()) != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            if (change.remove()) {
                if (db.update("delete from model_resource where id=? and enabled=false", change.id()) != 1)
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Disable before removal");
            } else {
                if (change.slots() < 1 || change.slots() > 10000 || change.weight() < 1 || change.weight() > 100
                        || change.rpm() < 1 || change.rpm() > 1000000 || change.tpm() < 1 || change.tpm() > 10000000000L)
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                if (db.update("update model_limits set slots=?,rpm=?,tpm=? where quota_id=?",
                        change.slots(), change.rpm(), change.tpm(), target.group()) == 0)
                    db.update("insert into model_limits values (?,?,?,?)", target.group(), change.slots(),
                            change.rpm(), change.tpm());
                db.update("insert into model_pool(account) values (?) on conflict do nothing", "dyn:" + target.group());
                db.update("delete from model_resource where id=?", change.id());
                db.update("insert into model_resource values (?,?,?,?,?)",
                        change.id(), target.group(), target.model(), change.weight(), change.enabled());
            }
            db.update("insert into model_changes(revision,actor,resource,action) values (?,?,?,?)",
                    change.revision()+1, actor, change.id(), change.remove() ? "REMOVE" : change.enabled() ? "ENABLE" : "DISABLE");
        });
    }
}
