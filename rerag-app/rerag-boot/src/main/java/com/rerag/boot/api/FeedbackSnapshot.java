package com.rerag.boot.api;

import com.rerag.service.observ.PiiRedactor;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Bound the evidence retained per answer. Never store the original draft, rejected text or model prompt. */
@Component
@Profile("lab")
public final class FeedbackSnapshot {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(FeedbackSnapshot.class);

    public FeedbackSnapshot(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        db.execute("""
            create table if not exists feedback_snapshot(
              trace_id text primary key references answer_trace(trace_id) on delete cascade,
              payload jsonb not null)
            """);
    }

    public record Passage(String chunk, long version, String anchor, String text) {}
    public record Search(String query, List<Passage> hits) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Replay(String variant, String model, String prompt, String answer, String rewrite,
                         List<Search> searches, List<Passage> citations, List<String> steps, String rolloutTag) {}

    static String clean(String value, int limit) {
        if (value == null) return "";
        String masked = PiiRedactor.redact(value);
        return masked.substring(0, masked.offsetByCodePoints(0, Math.min(limit, masked.codePointCount(0, masked.length()))));
    }

    static final class Capture {
        final List<Search> searches = new ArrayList<>();
        List<String> steps = List.of();
        String rolloutTag = "";
        synchronized void record(EvidenceQuery query, List<EvidenceHit> hits) {
            record(query.request().question(), hits);
        }
        synchronized void record(String query, List<EvidenceHit> hits) {
            if (searches.size() >= 8) return;
            searches.add(new Search(clean(query,2000), hits.stream().limit(10).map(h ->
                    new Passage(h.chunkId(),h.documentVersion(),clean(h.sourceAnchor(),320),clean(h.text(),1200))).toList()));
        }
    }

    void save(AnswerResponse response, Capture capture, String variant, String model, String prompt) {
        try {
            var citations = response.citations().stream().map(c -> new Passage(c.chunkId(),c.documentVersion(),
                    clean(c.sourceAnchor(),320),clean(c.text(),2000))).toList();
            var replay = new Replay(variant,model,prompt,clean(response.answer(),8000),
                    clean(response.rewrittenQuestion(),2000),capture.searches,citations,capture.steps,capture.rolloutTag);
            db.update("""
                insert into feedback_snapshot(trace_id,payload)
                select trace_id,?::jsonb from answer_trace where trace_id=? on conflict do nothing
                """,json.writeValueAsString(replay),response.traceId());
        } catch (RuntimeException failure) {
            // A diagnostic storage failure must not turn an already committed answer into an HTTP failure.
            LOG.warn("Feedback snapshot unavailable for {} ({})", response.traceId(),failure.getClass().getSimpleName());
        }
    }
}
