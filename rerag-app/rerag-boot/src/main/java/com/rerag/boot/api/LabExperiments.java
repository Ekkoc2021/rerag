package com.rerag.boot.api;

import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.*;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/lab")
public class LabExperiments {
    private final ReasoningGraph graph;
    private final AnswerRequestMapper mapper;
    private final UserGrantResolver users;
    private final ElasticsearchEvidenceIndex index;
    private final QueryPlanner planner;
    private final EvidenceAssessor assessor;
    private final AnswerGenerator generator;
    private final ChatClient model;
    private final ModelControl.Clients clients;
    private final String outline;
    private final AnswerResponseMapper responses;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public LabExperiments(ReasoningGraph graph, AnswerRequestMapper mapper, UserGrantResolver users,
            ElasticsearchProperties config, EmbeddingProvider embeddings, ObjectProvider<Reranker> reranker,
            QueryPlanner planner, EvidenceAssessor assessor, AnswerGenerator generator,
            ChatClient model, AnswerResponseMapper responses, JdbcTemplate db, ObjectMapper json,
            ModelControl.Clients clients, @org.springframework.beans.factory.annotation.Value("${rerag.course-outline:}") String outline) {
        this.clients = clients;
        this.outline = outline;
        this.graph = graph;
        this.mapper = mapper;
        this.users = users;
        this.index = new ElasticsearchEvidenceIndex(config, embeddings, reranker.getIfAvailable());
        this.planner = planner;
        this.assessor = assessor;
        this.generator = generator;
        this.model = model;
        this.responses = responses;
        this.db = db;
        this.json = json;
        db.execute("""
            create table if not exists lab_run (
              id uuid primary key, actor text not null, created timestamptz default now(),
              mode text not null, elapsed_ms bigint not null, report jsonb not null)
            """);
    }

    private ReasoningRequest request(String user, AnswerRequest body) {
        return mapper.toReasoningRequest(body, users.resolve(user)
                .orElseThrow(() -> new UserNotAuthorizedException("Unknown identity")));
    }

    @PostMapping("/study")
    public StudyRun.Report study(@RequestHeader("X-User-Id") String user,
                                 @RequestBody @Valid StudyRun.Options options) {
        var start = System.nanoTime();
        var req = request(user, new AnswerRequest(options.question(), Map.of(), null));
        if (!req.scope().courseOnly()) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN);
        var run = new StudyRun(options, index, start);
        var result = run.execute(req, clients, outline);
        var id = store(user, "STUDY41", start, Map.of("outcome", result.outcome(),
                "citations", ids(result.citations()), "rounds", result.rounds()));
        return run.report(responses.toResponse(result, id.toString()));
    }

    @PostMapping("/rank")
    public Map<String,Object> rank(@RequestHeader("X-User-Id") String user,
                                   @RequestBody @Valid AnswerRequest body) {
        long t = System.nanoTime();
        var req = request(user, body);
        var scope = req.scope();
        var policy = new EvidenceQuery.Request(req.question(), scope.dimensions(), scope.asOf(), 5);
        var result = index.compare(new EvidenceQuery(policy, scope.grantedSpaces()));
        var report = Map.of("lexical", ids(result.lexical()), "dense", ids(result.dense()),
                "fused", ids(result.fused()), "ranked", ids(result.ranked()),
                "vectorAvailable", result.vectorAvailable(), "rerank", result.rerankStatus());
        UUID id = store(user, "RANK", t, report);
        return Map.of("runId",id, "rankings",result);
    }

    private List<String> ids(List<EvidenceHit> hits) {
        return hits.stream().map(h -> h.chunkId()+"@"+h.documentVersion()).toList();
    }

    /** Replays the same graph as /answers without consulting the response cache. */
    @PostMapping("/diagnose")
    public Map<String,Object> diagnose(@RequestHeader("X-User-Id") String user,
                                       @RequestBody @Valid AnswerRequest body) {
        long t = System.nanoTime();
        var run = graph.inspect(request(user, body));
        var result = run.result();
        List<Map<String,Object>> steps = new ArrayList<>();
        for (int i = 0; i < result.subQuestions().size(); i++) {
            var sub = result.subQuestions().get(i);
            String assessment = i < result.assessments().size()
                    ? result.assessments().get(i).getClass().getSimpleName() : "Unavailable";
            steps.add(Map.of("document",Objects.toString(sub.documentId(),""), "assessment",assessment,
                    "candidates",run.candidates().getOrDefault(sub.id(),List.of())));
        }
        var diagnostic = Map.of("steps",steps, "eligible",run.eligible(), "verification",run.verification(),
                "rounds",result.rounds(), "outcome",result.outcome(),
                "refusal",String.valueOf(result.refusalReason()), "citations",ids(result.citations()));
        UUID id = store(user, "DIAGNOSE", t, diagnostic);
        return Map.of("runId",id,"response",responses.toResponse(result,id.toString()),"diagnostic",diagnostic);
    }

    @PostMapping("/experiment")
    public Map<String,Object> experiment(@RequestHeader("X-User-Id") String user,
            @RequestParam ExperimentPolicy.Strategy strategy,
            @RequestParam(defaultValue = "NONE") ExperimentPolicy.Expansion expansion,
            @RequestParam(defaultValue = "true") boolean generate,
            @RequestBody @Valid AnswerRequest body) {
        long t = System.nanoTime();
        var req = request(user, body);
        var policy = new ExperimentPolicy(strategy, expansion,
                strategy == ExperimentPolicy.Strategy.NAIVE ? index::denseOnly
                        : q -> index.compare(q, strategy == ExperimentPolicy.Strategy.ADVANCED
                                || strategy == ExperimentPolicy.Strategy.ADAPTIVE),
                prompt -> model.prompt().user(prompt).call().content());
        if (!generate) {
            var scope = req.scope();
            var hits = policy.retrieve(new EvidenceQuery(new EvidenceQuery.Request(
                    req.question(), scope.dimensions(), scope.asOf(), 5), scope.grantedSpaces()));
            UUID id = store(user, strategy+"/"+expansion, t,
                    Map.of("hits",ids(hits), "decisions",policy.decisions()));
            return Map.of("runId",id, "hits",hits, "decisions",policy.decisions());
        }
        var result = policy.answer(req, planner, assessor, generator);
        var id = store(user, strategy+"/"+expansion, t, Map.of("outcome",result.outcome(),
                "reason",String.valueOf(result.refusalReason()),"degraded",result.degraded(),
                "citations",ids(result.citations()),"decisions",policy.decisions()));
        return Map.of("runId",id,"response",responses.toResponse(result,id.toString()),
                "decisions",policy.decisions());
    }

    private UUID store(String actor, String mode, long start, Object report) {
        UUID id = UUID.randomUUID();
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        db.update("""
                insert into lab_run(id,actor,mode,elapsed_ms,report,created)
                values(?,?,?,?,?::jsonb,clock_timestamp() - ? * interval '1 millisecond')
                """, id, actor, mode, elapsed, json.writeValueAsString(report), elapsed);
        return id;
    }
}
