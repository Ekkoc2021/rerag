package com.rerag.boot.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** One fixed-window bucket per authenticated principal and lane, shared across JVMs.
 * Updates use PostgreSQL time and an atomic upsert. A full data lane cannot block cancellation. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
final class LiveQuota {
    private final JdbcTemplate db;

    LiveQuota(JdbcTemplate db) {
        this.db = db;
        db.execute("""
                create table if not exists live_rate (
                  tenant text not null, actor text not null, control boolean not null,
                  minute timestamptz not null, used int not null,
                  primary key(tenant,actor,control))
                """);
    }

    int retryAfter(String tenant, String actor, boolean control) {
        return db.queryForObject("""
                insert into live_rate(tenant,actor,control,minute,used)
                values (?,?,?,date_trunc('minute',statement_timestamp()),1)
                on conflict(tenant,actor,control) do update set
                  used=case when live_rate.minute<excluded.minute then 1 else least(121, live_rate.used+1) end,
                  minute=greatest(live_rate.minute,excluded.minute)
                returning case when used>120
                  then greatest(1,ceil(extract(epoch from minute+interval '1 minute'-statement_timestamp())))::int
                  else 0 end
                """,Integer.class,tenant,actor,control);
    }
}
