package com.rerag.boot.api;

import com.rerag.boot.iam.Permission;
import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.ingest.ChunkStrategy;
import com.rerag.service.retrieval.EmbeddingProvider;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Durable, at-least-once ingestion. A fenced lease and document version make redelivery safe. */
@RestController
@Profile("lab")
@EnableScheduling
@RequestMapping("/api/v1/platform/jobs")
public class IngestionQueue {
    @org.springframework.beans.factory.annotation.Value("${rerag.role:combined}")
    private String role = "combined";
    @org.springframework.beans.factory.annotation.Value("${rerag.ingestion.kafka.bootstrap:}")
    private String broker = "";
    private final JdbcTemplate db;
    private volatile boolean closing;

    @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    void beginShutdown() { closing = true; }
    private final DocumentCatalogService catalog;
    private final EmbeddingProvider embedding;
    private final TenantDirectory grants;
    private final ObjectMapper mapper;

    public IngestionQueue(JdbcTemplate db, DocumentCatalogService catalog, EmbeddingProvider embedding,
                          TenantDirectory grants, ObjectMapper mapper) {
        this.db=db;
        this.catalog=catalog;
        this.embedding=embedding;
        this.grants=grants;
        this.mapper=mapper;
        db.execute("""
            create table if not exists ingestion_job (
              id uuid primary key, actor text not null, space text not null, doc text not null,
              version bigint not null, strategy text not null, payload jsonb not null,
              state text not null default 'QUEUED', attempts int not null default 0,
              available timestamptz not null default now(), lease uuid, chunks int, error text,
              created timestamptz not null default now(), updated timestamptz not null default now(),
              unique(doc,version))
            """);
        db.execute("create index if not exists lab_ingestion_status on ingestion_job(state,created)");
        db.execute("create index if not exists ingestion_due on ingestion_job(available) where state in ('QUEUED','RUNNING')");
        // The job itself is the transactional outbox. No second write on submission.
        db.execute("alter table ingestion_job add column if not exists publish_after timestamptz default now()");
        db.execute("create index if not exists ingestion_signal on ingestion_job(publish_after) where state='QUEUED' and attempts=0 and publish_after is not null");
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,Object> enqueue(@RequestHeader("X-User-Id") String actor,
            @RequestParam(defaultValue="STRUCTURED") ChunkStrategy strategy,
            @RequestBody @Valid DocumentUploadRequest request) {
        String space = request.knowledgeSpace();
        if (!canPublish(actor, space))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (request.content() == null || request.content().isBlank() || request.contentBase64()!=null
                || request.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2097152
                || !request.filename().toLowerCase(java.util.Locale.ROOT).matches(".+[.](txt|md|markdown)"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Text document required");
        var payload = mapper.writeValueAsString(request);
        var result = db.queryForList("""
             insert into ingestion_job(id,actor,space,doc,version,strategy,payload)
             values(?,?,?,?,?,?,?::jsonb)
             on conflict(doc,version) do update set doc=excluded.doc
               where ingestion_job.actor=excluded.actor and ingestion_job.payload=excluded.payload
               and ingestion_job.strategy=excluded.strategy
             returning id,state
             """, UUID.randomUUID(),actor,space,request.documentId(),request.version(),strategy.name(),payload);
        if (result.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return result.getFirst();
    }

    private boolean canPublish(String actor, String space) {
        var access = grants.current(actor).access();
        return space != null && access.has(Permission.PUBLISH) && access.publicationSpaces().contains(space);
    }

    @GetMapping
    public List<Map<String,Object>> jobs(@RequestHeader("X-User-Id") String actor) {
        return db.queryForList("""
                select id,space,doc,version,strategy,state,attempts,chunks,error,updated from ingestion_job
                where space=any(?) order by created desc limit 100
                """, (Object) grants.current(actor).access().publicationSpaces().toArray(String[]::new));
    }

    @PostMapping("/{id}/retry")
    public Map<String,Boolean> retry(@RequestHeader("X-User-Id") String actor, @PathVariable UUID id) {
        int n = db.update("""
            update ingestion_job set state='QUEUED', attempts=0, lease=null, available=now(), updated=now(), error=null, publish_after=now()
            where id=? and state='FAILED' and space=any(?)
            """, id, grants.current(actor).access().publicationSpaces().toArray(String[]::new));
        if (n!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("queued",true);
    }

    @Scheduled(fixedDelayString="${rerag.worker-delay-ms:1500}")
    public void poll() {
        if ("api".equals(role)) return;
        db.update("""
            update ingestion_job set state='FAILED',lease=null,error='LEASE_EXPIRED',updated=now()
             where state='RUNNING' and available < now() and attempts>=3
            """);
        claim(null);
    }

    boolean claim(UUID signal) {
        if (closing) return false;
        UUID lease = UUID.randomUUID();
        // Only the initial delivery waits for Kafka. Expired claims and retries use the DB clock.
        String filter = signal != null ? " and id=? " : broker.isBlank() ? ""
                : " and (attempts>0 or updated < now()-interval '45 seconds') ";
        Object[] params = signal == null ? new Object[]{lease} : new Object[]{signal, lease};
        var tasks = db.queryForList("""
            with picked as (
              select id from ingestion_job where state in ('RUNNING','QUEUED')
              and available<=now() and attempts<3 %s order by available,created
              for update skip locked limit 1)
            update ingestion_job j set state='RUNNING', attempts=attempts+1,
                lease=?, available=now()+interval '10 minutes', updated=now()
            from picked where picked.id=j.id
            returning j.id,actor,space,strategy,payload::text as body
            """.formatted(filter), params);
        if (tasks.isEmpty()) return false;
        var job = tasks.getFirst();
        if (!canPublish((String) job.get("actor"), (String) job.get("space"))) {
            JobFence.finish(db, """
                    update ingestion_job set state='FAILED',error='ACCESS_REVOKED',lease=null,updated=now()
                    """, job.get("id"), lease);
            return true;
        }
        try {
            var doc = mapper.readValue((String)job.get("body"),DocumentUploadRequest.class);
            var result = catalog.upload((String)job.get("actor"),(String)job.get("space"),doc,
                    ChunkStrategy.valueOf((String)job.get("strategy")),embedding);
            JobFence.finish(db, """
                update ingestion_job set state='DONE',chunks=?,error=null,lease=null,updated=now()
                """,result.chunkCount(),job.get("id"),lease);
        } catch (RuntimeException error) {
            JobFence.finish(db, """
                update ingestion_job set state=case when attempts>=3 then 'FAILED' else 'QUEUED' end,
                  available=now()+(interval '3 seconds' * attempts * attempts),error=?,lease=null,updated=now()
                """,error.getClass().getSimpleName(),job.get("id"),lease);
        }
        return true;
    }
}
