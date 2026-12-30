package com.rerag.boot.api;

import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.Rankings;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

/** Request-local teaching projection. No cache, draft, chain of thought, admin prompt or chat history. */
public final class StudyRun implements ModelControl.Observer {
    public record Options(@NotBlank @Size(max = 500) String question,
                          @NotNull ExperimentPolicy.Expansion expansion,
                          @Min(1) @Max(10) int topK, @Min(1) @Max(200) int constant,
                          boolean vectors, boolean rerank) {}

    public record Stage(String name, long atMs) {}
    public record Usage(String stage, String model, Integer input, Integer output) {}
    public record Row(String id, String source, String preview,
                      Integer lexical, Double bm25, Integer dense, Double vectorScore,
                      Integer fused, Double rrf, Integer ranked) {}
    public record Search(String query, String document, int limit, boolean vectorAvailable,
                         String rerankStatus, List<Row> rows, long ms) {}
    public record AssessmentView(String question, String verdict, List<String> candidates) {}
    public record Report(Options options, long ms, List<Stage> stages, List<Search> searches,
                         List<ExperimentPolicy.Decision> decisions, List<AssessmentView> assessments,
                         List<String> eligible, List<String> prompts, List<Usage> usage,
                         boolean fallback, String verification, AnswerResponse response) {}

    private final Options options;
    private final ElasticsearchEvidenceIndex index;
    private final long start;
    private final List<Stage> stages = new ArrayList<>();
    private final List<Search> searches = new ArrayList<>();
    private final List<Usage> usage = new CopyOnWriteArrayList<>();
    private final List<String> prompts = new ArrayList<>();
    private volatile String stage = "init";
    private volatile boolean fallback;
    private ReasoningGraph.Inspection inspection;
    private List<ExperimentPolicy.Decision> decisions;

    StudyRun(Options options, ElasticsearchEvidenceIndex index, long start) {
        this.options = options;
        this.index = index;
        this.start = start;
    }

    private static long elapsed(long since) {
        return (System.nanoTime() - since) / 1_000_000;
    }

    @Override public void beforeCall(Prompt prompt) {
        if (!"generate".equals(stage)) return;
        // Only the public course generator's user message, including its evidence numbers and schema.
        for (var message : prompt.getInstructions()) {
            if (message instanceof UserMessage user) prompts.add(user.getText());
        }
    }

    @Override public void invoked(String model, Integer input, Integer output) {
        usage.add(new Usage(stage, model, input, output));
    }

    @Override public void fallback() { fallback = true; }

    ReasoningResult execute(ReasoningRequest request, ModelControl.Clients clients, String outline) {
        if (!request.scope().courseOnly()) throw new IllegalArgumentException("course only");
        var model = clients.measured(this);
        var policy = new ExperimentPolicy(ExperimentPolicy.Strategy.RERAG, options.expansion(),
                this::search, text -> model.prompt().user(text).call().content());
        policy.progress(name -> {
            stage = name;
            stages.add(new Stage(name, elapsed(start)));
        });
        inspection = policy.inspect(request, new LlmQueryPlanner(model, outline),
                new LlmEvidenceAssessor(model), new LlmAnswerGenerator(model));
        decisions = policy.decisions();
        return inspection.result();
    }

    private Rankings search(EvidenceQuery original) {
        long since = System.nanoTime();
        var r = original.request();
        int limit = Math.min(r.limit(), options.topK());
        var query = new EvidenceQuery(new EvidenceQuery.Request(r.question(), r.dimensions(), r.asOf(), limit),
                original.grantedSpaces(), original.documentId());
        var scores = new ElasticsearchEvidenceIndex.ScoreSheet();
        var ranks = index.study(query, options.vectors(), options.rerank(), options.constant(), scores);
        searches.add(new Search(r.question(), original.documentId(), limit, ranks.vectorAvailable(),
                ranks.rerankStatus(), rows(ranks, scores, options.constant()), elapsed(since)));
        return ranks;
    }

    private static Map<String,Integer> positions(List<EvidenceHit> hits) {
        Map<String,Integer> result = new HashMap<>();
        for (var hit : hits) result.putIfAbsent(hit.chunkId(), result.size() + 1);
        return result;
    }

    static List<Row> rows(Rankings ranks, ElasticsearchEvidenceIndex.ScoreSheet scores, int k) {
        var words = positions(ranks.lexical());
        var vectors = positions(ranks.dense());
        var fused = positions(ranks.fused());
        var selected = positions(ranks.ranked());
        List<Row> rows = new ArrayList<>();
        for (var hit : ranks.fused()) {
            String id = hit.chunkId();
            Integer a = words.get(id);
            Integer b = vectors.get(id);
            double rrf = (a == null ? 0 : 1.0 / (k + a)) + (b == null ? 0 : 1.0 / (k + b));
            if (fused.get(id) > 10 && !selected.containsKey(id)) continue;
            rows.add(new Row(id + "@" + hit.documentVersion(), hit.sourceAnchor(),
                    hit.text().substring(0, Math.min(320, hit.text().length())),
                    a, scores.score(hit, false), b, scores.score(hit, true),
                    fused.get(id), ranks.vectorAvailable() ? rrf : null, selected.get(id)));
        }
        return List.copyOf(rows);
    }

    Report report(AnswerResponse response) {
        List<AssessmentView> assessments = new ArrayList<>();
        var result = inspection.result();
        for (int i = 0; i < result.subQuestions().size(); i++) {
            var sub = result.subQuestions().get(i);
            String verdict = i < result.assessments().size()
                    ? result.assessments().get(i).getClass().getSimpleName() : "Unavailable";
            assessments.add(new AssessmentView(sub.text(), verdict,
                    inspection.candidates().getOrDefault(sub.id(), List.of())));
        }
        return new Report(options, elapsed(start), stages, searches, decisions, assessments,
                inspection.eligible(), prompts, usage, fallback, inspection.verification(), response);
    }
}
