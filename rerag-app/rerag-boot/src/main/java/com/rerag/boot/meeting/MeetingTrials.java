package com.rerag.boot.meeting;

import com.rerag.boot.api.AnswerRequest;
import com.rerag.boot.api.AnswerRequestMapper;
import com.rerag.boot.api.AnswerResponse;
import com.rerag.boot.api.AnswerResponseMapper;
import com.rerag.boot.api.ModelControl;
import com.rerag.boot.graph.GraphRetrieval;
import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

/** Lab only. Every arm uses the same single lookup, scope, model and final verification.
 * Gold labels and client-supplied candidate chunks are intentionally absent from the API. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/meeting/trials")
public class MeetingTrials {
    public enum Arm {
        A(false, false, false, false),
        B(false, true, false, false),
        C(true, false, true, false),
        D(true, true, true, false),
        VERIFIED(true, true, true, false),
        RANK_ONLY(true, true, false, false),
        RETRY(true, true, true, true),
        GLOBAL(true, true, true, false),
        ROUTED(false, true, false, false);

        final boolean graph, concise, hints, retry;
        Arm(boolean graph, boolean concise, boolean hints, boolean retry) {
            this.graph = graph;
            this.concise = concise;
            this.hints = hints;
            this.retry = retry;
        }
    }

    public record Result(Arm arm, AnswerResponse response, List<String> candidates, List<String> eligible,
                         String verification, int calls, Integer tokens, boolean fallback) {}
    private final ModelControl.Clients clients;
    private final TenantDirectory directory;
    private final AnswerRequestMapper requests;
    private final AnswerResponseMapper responses;
    private final GraphRetrieval graph;
    private final ElasticsearchEvidenceIndex index;

    public MeetingTrials(ModelControl.Clients clients, TenantDirectory directory, AnswerRequestMapper requests,
                         AnswerResponseMapper responses, GraphRetrieval graph, ElasticsearchProperties config,
                         EmbeddingProvider embeddings, ObjectProvider<Reranker> reranker) {
        this.clients = clients;
        this.directory = directory;
        this.requests = requests;
        this.responses = responses;
        this.graph = graph;
        this.index = new ElasticsearchEvidenceIndex(config, embeddings, reranker.getIfAvailable());
    }

    private static class Usage implements ModelControl.Observer {
        int calls;
        Integer tokens = 0;
        boolean fallback;
        @Override public void invoked(String model, Integer input, Integer output) {
            calls++;
            if (input == null || output == null) tokens = null;
            else if (tokens != null) tokens += input + output;
        }
        @Override public void fallback() { fallback = true; }
    }

    static Arm route(String question) {
        if (question.matches("(?s).*(分别|各自|概括).*(配备|设备).*")) return Arm.GLOBAL;
        return question.matches("(?s).*(驻地|维护团队|什么型号).*") ? Arm.D : Arm.B;
    }

    @PostMapping("/{variant}")
    public Result run(@RequestHeader("X-User-Id") String actor, @PathVariable Arm variant,
                      @Valid @RequestBody AnswerRequest input) {
        var req = requests.toReasoningRequest(input, directory.current(actor).access().spaces());
        Arm arm = variant == Arm.ROUTED ? route(req.question()) : variant;
        if (arm == Arm.VERIFIED) {
            var exact = graph.exact(req, true);
            if (exact.isPresent()) {
                var proof = exact.get();
                var inspection = proof.inspection();
                return new Result(arm, responses.toResponse(inspection.result(), UUID.randomUUID().toString()),
                        proof.path().stream().map(EvidenceHit::chunkId).toList(), inspection.eligible(),
                        inspection.verification(), 0, 0, false);
            }
            arm = Arm.D;
        }
        var criteria = new EvidenceQuery.Request(req.question(), req.scope().dimensions(), req.scope().asOf(), 5);
        var query = new EvidenceQuery(criteria, req.scope().grantedSpaces());
        var advice = new GraphGuidance(arm.concise, arm.retry);
        var ranked = arm.graph ? graph.rank(query, arm == Arm.GLOBAL, advice) : index.compare(query);
        var hits = ranked.ranked().stream().limit(5).toList();
        var usage = new Usage();
        var client = clients.measured(usage);
        var generator = new LlmAnswerGenerator(client, null, "", Set.of(), ignored -> false,
                arm.hints ? advice : new GraphGuidance(arm.concise, arm.retry));
        var assessor = new LlmEvidenceAssessor(client, arm.hints ? advice : null);
        var inspection = new ReasoningGraph(
                (q, scope, gaps) -> List.of(new SubQuestion("trial", q, criteria)),
                (sub, candidates) -> {
                    if (candidates.isEmpty()) return new Assessment.Unanswerable("No visible sources");
                    var verdict = assessor.assess(sub, candidates, req.scope());
                    return verdict instanceof Assessment.Gap
                            ? new Assessment.Unanswerable("Fixed retrieval budget") : verdict;
                }, ignored -> hits, generator).inspect(req);
        return new Result(arm, responses.toResponse(inspection.result(), UUID.randomUUID().toString()),
                hits.stream().map(EvidenceHit::chunkId).toList(), inspection.eligible(),
                inspection.verification(), usage.calls, usage.tokens, usage.fallback);
    }
}
