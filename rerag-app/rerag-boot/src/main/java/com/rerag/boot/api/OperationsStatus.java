package com.rerag.boot.api;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

@Profile("lab")
@RestController
public class OperationsStatus {
    @org.springframework.beans.factory.annotation.Autowired
    private CapacitySnapshot capacity;
    private final JdbcTemplate db;
    private final QualityPulse pulse;
    private final Optional<MilvusStore> vectors;
    private final SharedAnswerCache cache;
    private final String deployment;
    private final BigDecimal inputPrice;
    private final BigDecimal outputPrice;

    public OperationsStatus(JdbcTemplate db,SharedAnswerCache cache,QualityPulse pulse,
            Optional<MilvusStore> vectors,
            @Value("${rerag.deployment}") String deployment,
            @Value("${rerag.chat-input-price-per-million:-1}") BigDecimal input,
            @Value("${rerag.chat-output-price-per-million:-1}") BigDecimal output) {
        this.db=db;
        this.pulse=pulse;
        this.cache=cache;
        this.vectors = vectors;
        this.deployment=deployment;
        inputPrice=input;
        outputPrice=output;
        db.execute("""
            create table if not exists operation_alert (
              category text primary key, opened timestamptz not null, last_seen timestamptz not null,
              occurrences bigint not null, resolved timestamptz)
            """);
    }

    @Scheduled(fixedDelay=30000,initialDelay=30000)
    public void scan() {
        signal("MODEL_FALLBACK",db.queryForObject("select exists(select from chat_usage where fallback and created>now()-interval '5 minutes')",Boolean.class));
        signal("JOB_FAILURE",db.queryForObject("select exists(select 1 from ingestion_job where state='FAILED')",Boolean.class));
        signal("HTTP_ERROR",db.queryForObject("select count(*)>=3 from lab_audit where created>now()-interval '5 minutes' and status>=500",Boolean.class));
        signal("MODEL_ERROR",db.queryForObject("select count(*)>=3 from chat_usage where created>now()-interval '5 minutes' and not ok",Boolean.class));
        // Only the optional projection owns vector_release. An ES-only lab must still sample quality.
        signal("VECTOR_BEHIND", vectors.map(MilvusStore::behind).orElse(false));
        signal("QUALITY_DRIFT",pulse.sample().alert());
    }

    private void signal(String category,boolean alert) {
        if (alert) db.update("""
            insert into operation_alert values(?,now(),now(),1,null)
            on conflict(category) do update set
              opened=case when operation_alert.resolved is null then operation_alert.opened else now() end,
              last_seen=now(), occurrences=operation_alert.occurrences+1, resolved=null
            """,category);
        else db.update("update operation_alert set resolved=now() where category=? and resolved is null",category);
    }

    @GetMapping("/api/v1/platform/status")
    public Map<String,Object> status() {
        var out = new LinkedHashMap<String,Object>();
        out.put("deployment",deployment);
        if (capacity != null) out.put("capacity", capacity.read());
        out.put("quality",pulse.recent(12));
        out.put("epoch",cache.current());
        out.put("cache",Map.of("live",cache.size(),"hits",cache.hits(),"errors",cache.failures()));
        out.put("traffic",db.queryForMap("""
            select count(*) as requests,count(*) filter(where status>=500) as errors,
             coalesce(percentile_disc(.95) within group (order by ms),0) as p95
            from lab_audit where operation='POST /api/v1/answers' and created>now()-interval '24 hours'
            """));
        var usage=db.queryForList("""
            select model,count(*) as calls, count(*) filter(where fallback) as fallbacks,
              count(*) filter(where not ok) as errors, sum(input) as input,sum(output) as output,
              count(*) filter(where input is null or output is null) as unknown
            from chat_usage where created>now()-interval '24 hours' group by model order by model
            """);
        if (inputPrice.signum()>=0 && outputPrice.signum()>=0) {
            for (var u: usage) {
                if (((Number) u.get("unknown")).longValue()!=0) continue;
                var cost=inputPrice.multiply(new BigDecimal(u.get("input").toString()))
                        .add(outputPrice.multiply(new BigDecimal(u.get("output").toString()))).movePointLeft(6);
                u.put("estimatedCost",cost);
            }
        }
        out.put("usage",usage);
        out.put("jobs",db.queryForList("select state,count(*) as total from ingestion_job group by state order by state"));
        out.put("alerts",db.queryForList("select category,opened,last_seen from operation_alert where resolved is null order by category"));
        out.put("vectors", vectors.map(MilvusStore::activeReleases).orElseGet(List::of));
        out.put("policies",db.queryForList("""
             select mode,count(*) as runs,round(avg(elapsed_ms)) as ms from lab_run
             where created>now()-interval '24 hours' group by mode order by runs desc limit 15
             """));
        return out;
    }
}
