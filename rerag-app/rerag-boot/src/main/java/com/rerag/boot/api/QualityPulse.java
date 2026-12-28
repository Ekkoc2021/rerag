package com.rerag.boot.api;

import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Per-deployment database. Persist one aggregate per closed minute. No prompt, identity or answer text. */
@Component
@Profile("lab")
final class QualityPulse {
    record Window(Instant end, int fresh, int cached, int refused, int verificationFailures,
                  int degraded, int uncited, long p95, int feedback, int negative) {
        boolean alert() {
            return uncited > 0 || degraded > 0
                    || fresh >= 10 && (verificationFailures * 10 >= fresh || p95 > 15000)
                    || feedback >= 5 && negative * 5 >= feedback;
        }
    }

    private final JdbcTemplate db;

    QualityPulse(JdbcTemplate db) {
        this.db = db;
        db.execute("""
                create table if not exists quality_pulse(
                    window_end timestamptz primary key, fresh int not null, cached int not null,
                    refused int not null, verification_failures int not null, degraded int not null,
                    uncited int not null, p95 bigint not null, feedback int not null, negative int not null)
                """);
    }

    Window sample() {
        db.update("""
                with boundary as (select date_trunc('minute',now()) as cutoff),
                answers as (
                    select * from answer_trace,boundary
                    where created_at >= cutoff-interval '5 minutes' and created_at < cutoff
                ), opinions as (
                    select * from lab_feedback,boundary
                    where updated >= cutoff-interval '5 minutes' and updated < cutoff
                )
                insert into quality_pulse
                select (select cutoff from boundary), count(*) filter(where not cached), count(*) filter(where cached),
                    count(*) filter(where outcome <> 'ANSWER_READY'),
                    count(*) filter(where refusal_reason = 'VERIFICATION_FAILED'), count(*) filter(where degraded),
                    count(*) filter(where outcome = 'ANSWER_READY' and citation_count = 0),
                    coalesce(percentile_disc(.95) within group(order by duration_millis) filter(where not cached),0),
                    (select count(*) from opinions), (select count(*) from opinions where not positive)
                from answers on conflict(window_end) do nothing
                """);
        db.update("delete from quality_pulse where window_end < now()-interval '30 days'");
        return recent(1).getFirst();
    }

    List<Window> recent(int limit) {
        return db.query("select * from quality_pulse order by window_end desc limit ?",
                (rs,n) -> new Window(rs.getTimestamp("window_end").toInstant(),rs.getInt("fresh"),
                        rs.getInt("cached"),rs.getInt("refused"),rs.getInt("verification_failures"),
                        rs.getInt("degraded"),rs.getInt("uncited"),rs.getLong("p95"),
                        rs.getInt("feedback"),rs.getInt("negative")),limit);
    }
}
