package com.rerag.boot.telecom;

import com.rerag.boot.iam.TenantDirectory.Session;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import static com.rerag.boot.telecom.OperatorIndex.Scene;

/** Scoped read model. The synthetic primary lab is the only tenant with an external demo ledger. */
@Repository
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.dispatch")
class CaseBook {
    record Ticket(String subject, String reference, String lifecycle, long version) {}
    record Count(String scene, String lifecycle, int total) {}
    private final JdbcTemplate db;

    CaseBook(JdbcTemplate db, PlatformTransactionManager manager, @Value("${rerag.deployment}") String tenant) {
        this.db = db;
        if (!"primary".equals(tenant)) throw new IllegalStateException("Dispatch requires the primary lab");
        new TransactionTemplate(manager).executeWithoutResult(tx -> initialize());
    }

    private void initialize() {
        db.execute("select pg_advisory_xact_lock(73011045)");
        db.execute("""
                create table if not exists lab_telecom_case (
                  tenant text not null, owner_id text not null, scene text not null,
                  ticket text not null, subject text not null, reference text not null,
                  lifecycle text not null check(lifecycle in ('OPEN','CANCELLED')),
                  revision bigint not null default 1 check(revision > 0),
                  primary key(tenant, owner_id, scene, ticket))
                """);
        // The two roles share only the public demo cases. N101 belongs solely to the operator.
        for (String owner : List.of("learner", "curator")) {
            seed(owner, Scene.SHOP, "S100", "银杏卡 营业厅续费", "OPEN");
            for (String number : List.of("F100","F101","F102","F103","F104","F105")) {
                seed(owner, Scene.FIELD, number, "海棠宽带 城区报修", number.equals("F102") ? "CANCELLED" : "OPEN");
            }
            seed(owner, Scene.NETWORK, "N100", "青石汇聚环 主路由抖动", "OPEN");
        }
        seed("curator", Scene.NETWORK, "N101", "青石汇聚环 主路由抖动", "OPEN");
    }

    private void seed(String owner, Scene scene, String number, String subject, String lifecycle) {
        db.update("""
                insert into lab_telecom_case(tenant,owner_id,scene,ticket,subject,reference,lifecycle)
                values('primary',?,?,?,?,?,?) on conflict do nothing
                """, owner,scene.name(),number,subject,number,lifecycle);
    }

    Ticket find(Session user, Scene scene, String ticket) {
        return db.query("""
                select subject,reference,lifecycle,revision from lab_telecom_case
                where tenant=? and owner_id=? and scene=? and ticket=?
                """, (rs,n) -> new Ticket(rs.getString(1),rs.getString(2),rs.getString(3),rs.getLong(4)),
                user.tenant(),user.actor(),scene.name(),ticket).stream().findFirst().orElse(null);
    }

    List<Count> stats(Session user) {
        return db.query("""
                select scene,lifecycle,count(distinct reference) from lab_telecom_case
                where tenant=? group by scene,lifecycle order by scene,lifecycle
                """, (rs,n) -> new Count(rs.getString(1),rs.getString(2),rs.getInt(3)),user.tenant());
    }
}
