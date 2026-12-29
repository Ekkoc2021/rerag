package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Approval is deliberately a separate HTTP operation. Publication never runs inside a long SQL transaction. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/lab")
public class LabOperations {
    private final JdbcTemplate db;
    private final DocumentCatalogService documents;
    private final ObjectMapper json;

    private final TenantDirectory directory;

    public LabOperations(JdbcTemplate db, DocumentCatalogService documents, ObjectMapper json,
                         TenantDirectory directory) {
        this.directory = directory;
        this.db = db;
        this.documents = documents;
        this.json = json;
        db.execute("""
            create table if not exists lab_submission (
              id uuid primary key, doc text not null, version bigint not null,
              payload jsonb not null, author text not null, reviewer text,
              state text not null, updated timestamptz default now(), unique(doc,version))
            """);
        db.execute("""
            create table if not exists lab_feedback (
              trace_id text primary key references answer_trace(trace_id) on delete cascade,
              positive boolean not null, note text not null, updated timestamptz default now())
            """);
        db.execute("""
            alter table lab_feedback
                add column if not exists handled_by text,
                add column if not exists handled_at timestamptz,
                add column if not exists resolution text,
                add column if not exists reason text,
                add column if not exists suggestion text,
                add column if not exists reuse boolean not null default false
            """);
    }

    @PostMapping("/submissions")
    public Map<String,Object> submit(@RequestHeader("X-User-Id") String actor,
                                    @Valid @RequestBody DocumentUploadRequest doc) {
        if (!doc.documentId().startsWith("sandbox-")
                || !"sandbox".equals(doc.knowledgeSpace()) || doc.contentBase64()!=null
                || doc.content()==null || doc.content().isBlank() || doc.content().length()>200000
                || !doc.filename().endsWith(".md")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        UUID id = UUID.randomUUID();
        int n = db.update("""
            insert into lab_submission(id,doc,version,payload,author,state)
              values(?,?,?,?::jsonb,?,'PENDING') on conflict(doc,version) do nothing
            """,id,doc.documentId(),doc.version(),json.writeValueAsString(doc),actor);
        if (n != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("id",id,"state","PENDING");
    }

    @GetMapping("/submissions")
    public List<Map<String,Object>> submissions() {
        return db.queryForList("""
            select id,doc,version,author,state,updated,left(payload->>'content',300) as preview
              from lab_submission order by updated desc limit 50
            """);
    }

    @GetMapping("/submissions/{id}")
    public Map<String,Object> inspect(@PathVariable UUID id) {
        return db.queryForMap("""
            select cur.payload::text as proposed,
              (select prev.payload::text from lab_submission prev
               where prev.doc=cur.doc and prev.version<cur.version and prev.state='PUBLISHED'
               order by prev.version desc limit 1) as previous
              from lab_submission cur where cur.id=?
            """,id);
    }

    @PostMapping("/submissions/{id}/{action}")
    public Map<String,Object> decide(@RequestHeader("X-User-Id") String actor,
                                     @PathVariable UUID id, @PathVariable String action) {
        if (!Set.of("reject","approve").contains(action))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        boolean reject = action.equals("reject");
        int n=db.update("""
            update lab_submission set reviewer=?,state=?,updated=now()
              where id=? and state in ('PENDING','FAILED') and author<>?
            """,actor,reject?"REJECTED":"PUBLISHING",id,actor);
        if(n!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if(reject) return Map.of("state","REJECTED");
        try {
            var payload=db.queryForObject("select payload::text from lab_submission where id=?",String.class,id);
            var dto=json.readValue(payload,DocumentUploadRequest.class);
            var result=documents.upload(actor,"sandbox",dto);
            db.update("update lab_submission set state='PUBLISHED',updated=now() where id=?",id);
            return Map.of("state","PUBLISHED","publication",result);
        } catch(RuntimeException failure) {
            db.update("update lab_submission set state='FAILED',updated=now() where id=? and state='PUBLISHING'",id);
            throw failure;
        }
    }

    public record Feedback(@NotBlank @Size(max=64) String traceId, @NotNull Boolean positive,
                           @NotNull @Size(max=600) String note,
                           @Pattern(regexp="WRONG|CITATION|OUTDATED|PARTIAL|REFUSAL|INTENT|OTHER") String reason,
                           @Size(max=2000) String suggestion, Boolean reuse) {}

    @PostMapping("/feedback")
    public Map<String,Boolean> feedback(@RequestHeader("X-User-Id") String actor,
                                        @Valid @RequestBody Feedback feedback) {
        int n=db.update("""
            insert into lab_feedback(trace_id,positive,note,reason,suggestion,reuse)
              select trace_id,?,?,?,?,? from answer_trace where trace_id=? and user_id=? and created_at>?
              on conflict(trace_id) do update set positive=excluded.positive,note=excluded.note,updated=clock_timestamp(),
                  reason=excluded.reason,suggestion=excluded.suggestion,reuse=excluded.reuse,
                  handled_by=null,handled_at=null,resolution=null
            """,feedback.positive(),mask(feedback.note()),feedback.positive()?null:feedback.reason(),
                mask(feedback.suggestion()),Boolean.TRUE.equals(feedback.reuse()),feedback.traceId(),actor,historyAfter(actor));
        if(n==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("saved",true);
    }

    private static String mask(String text) {
        return com.rerag.service.observ.PiiRedactor.redact(Objects.toString(text,"").strip());
    }

    @GetMapping("/audit")
    public List<Map<String,Object>> audit() {
        return db.queryForList("select * from lab_audit order by id desc limit 100");
    }

    @GetMapping("/runs")
    public List<Map<String,Object>> runs(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
            select id,mode,elapsed_ms,created,report::text as summary
              from lab_run where actor=? and created>? order by created desc limit 50
            """,actor,historyAfter(actor));
    }

    private java.sql.Timestamp historyAfter(String actor) {
        return java.sql.Timestamp.from(directory.current(actor).access().historyAfter());
    }
}
