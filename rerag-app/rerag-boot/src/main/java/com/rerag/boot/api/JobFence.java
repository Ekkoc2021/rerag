package com.rerag.boot.api;

import org.springframework.jdbc.core.JdbcTemplate;

/** Atomic ownership test on every terminal transition, including retry scheduling. */
final class JobFence {
    private JobFence() {}

    static boolean finish(JdbcTemplate db, String update, Object... params) {
        int changed = db.update(update + """
                 where id=? and lease=? and state='RUNNING' and available>current_timestamp
                """, params);
        if (changed == 0) System.getLogger(JobFence.class.getName()).log(
                System.Logger.Level.WARNING, "Ignored stale ingestion completion for {0}",params[params.length-2]);
        return changed == 1;
    }
}
