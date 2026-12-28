package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read models for the management UI. Identities always come from the authenticated request. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/admin")
public class AdminQueries {
    private final JdbcTemplate db;
    private final TenantDirectory directory;
    private final DocumentCatalogService catalog;

    public AdminQueries(JdbcTemplate db, TenantDirectory directory, DocumentCatalogService catalog) {
        this.db = db;
        this.directory = directory;
        this.catalog = catalog;
    }

    @GetMapping("/documents/{documentId}/versions")
    public List<DocumentDetailResponse> versions(@RequestHeader("X-User-Id") String actor,
                                                  @PathVariable String documentId) {
        return catalog.versions(actor, documentId);
    }

    @GetMapping("/submissions")
    public List<Map<String, Object>> submissions(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select id,doc,version,author,reviewer,state,updated,left(payload->>'content',300) as preview
                from lab_submission where author=? and updated>?
                order by updated desc,id limit 100
                """, actor, cutoff(actor));
    }

    @GetMapping("/conversations")
    public List<Map<String, Object>> conversations(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select conversation_id as id,title,last_seq as messages,updated_at as updated
                from conversation where user_id=? and status='ACTIVE' and created_at>?
                order by updated_at desc,conversation_id limit 100
                """, actor, cutoff(actor));
    }

    private Timestamp cutoff(String actor) {
        return Timestamp.from(directory.current(actor).access().historyAfter());
    }

    /** Twenty-four consecutive hours ending now. Empty buckets are actual zero counts. */
    @GetMapping("/activity")
    public List<Map<String, Object>> activity() {
        return db.queryForList("""
                with hours as (
                    select generate_series(now()-interval '24 hours',now()-interval '1 hour',
                                           interval '1 hour') as start_at
                ), counts as (
                    select date_bin(interval '1 hour',created,now()) as start_at,
                           count(*) as requests, count(*) filter(where status>=500) as errors
                    from lab_audit where operation='POST /api/v1/answers'
                      and created>=now()-interval '24 hours' and created<now()
                    group by 1
                )
                select hours.start_at as start, coalesce(requests,0) as requests, coalesce(errors,0) as errors
                from hours left join counts using(start_at) order by hours.start_at
                """);
    }
}
