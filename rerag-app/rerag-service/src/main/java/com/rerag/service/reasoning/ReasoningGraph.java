package com.rerag.service.reasoning;

import static com.alibaba.cloud.ai.graph.StateGraph.END;
import static com.alibaba.cloud.ai.graph.StateGraph.START;
import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import java.util.function.Consumer;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Wires the evidence-sufficiency slice with the real Spring AI Alibaba Graph API:
 *
 * <pre>
 * START -> analyze --escalate--> finalize -> END
 *              \--plan--> plan -> retrieve -> reflect --replan--> plan (gap, round 1)
 *                                                \--generate--> generate -> verify -> finalize
 *                                                \--finalize--> finalize (limit/blocked/refused)
 * </pre>
 *
 * The graph structure lives only here; nodes read and write only {@link ReasoningStateKeys}.
 * A compiled instance can be shared, but concurrent {@link #run(ReasoningRequest)} calls require
 * the supplied planner, assessor, retriever and answer generator to be thread-safe; the graph
 * keeps no per-run mutable fields.
 */
public final class ReasoningGraph {

    public static final int MAX_RETRIEVAL_ROUNDS = 2;

    private static final String ANALYZE = "analyze";
    private static final String PLAN = "plan";
    private static final String RETRIEVE = "retrieve";
    private static final String REFLECT = "reflect";
    private static final String GENERATE = "generate";
    private static final String VERIFY = "verify";
    private static final String FINALIZE = "finalize";

    private final CompiledGraph compiled;
    private final EvidenceRetriever retriever;

    /** Observe each actual search without changing its result, scope or ordering. */
    public ReasoningGraph withModels(QueryPlanner planner, EvidenceAssessor assessor, AnswerGenerator generator,
            java.util.function.BiConsumer<com.rerag.service.retrieval.EvidenceQuery,
            java.util.List<com.rerag.service.retrieval.EvidenceHit>> observer) {
        return new ReasoningGraph(planner, assessor, query -> {
            var hits = retriever.search(query);
            observer.accept(query, hits);
            return hits;
        }, generator);
    }

    public ReasoningGraph withModels(QueryPlanner planner, EvidenceAssessor assessor, AnswerGenerator generator) {
        return new ReasoningGraph(planner, assessor, retriever, generator);
    }

    public ReasoningGraph(QueryPlanner planner, EvidenceAssessor assessor, EvidenceRetriever retriever,
                          AnswerGenerator answerGenerator) {
        this(planner, assessor, retriever, answerGenerator, false);
    }

    ReasoningGraph(QueryPlanner planner, EvidenceAssessor assessor, EvidenceRetriever retriever,
                   AnswerGenerator answerGenerator, boolean parallelPair) {
        this(planner, assessor, retriever, answerGenerator, parallelPair, ignored -> {});
    }

    private static NodeAction report(Consumer<String> observer, String stage, NodeAction action) {
        return state -> {
            observer.accept(stage);
            return action.apply(state);
        };
    }

    ReasoningGraph(QueryPlanner planner, EvidenceAssessor assessor, EvidenceRetriever retriever,
                   AnswerGenerator answerGenerator, boolean parallelPair, Consumer<String> progress) {
        Objects.requireNonNull(planner, "planner");
        Objects.requireNonNull(assessor, "assessor");
        this.retriever = Objects.requireNonNull(retriever, "retriever");
        Objects.requireNonNull(answerGenerator, "answerGenerator");
        try {
            // No checkpoint saver: this slice never resumes a run, so any saver would only retain
            // one full state per request forever. When resume/restart is introduced, register a
            // Redis (or database) saver here instead of the framework's default in-memory one.
            CompileConfig compileConfig = CompileConfig.builder()
                    .saverConfig(SaverConfig.builder().build())
                    .build();
            this.compiled = new StateGraph("rerag-reasoning", ReasoningStateKeys::strategies)
                    .addNode(ANALYZE, node_async(report(progress, ANALYZE, new AnalyzeNode())))
                    .addNode(PLAN, node_async(report(progress, PLAN, new PlanNode(planner))))
                    .addNode(RETRIEVE, node_async(report(progress, RETRIEVE, new RetrieveNode(retriever))))
                    .addNode(REFLECT, node_async(report(progress, REFLECT, new ReflectNode(assessor, parallelPair))))
                    .addNode(GENERATE, node_async(report(progress, GENERATE, new GenerateNode(answerGenerator))))
                    .addNode(VERIFY, node_async(report(progress, VERIFY, new VerifyNode(answerGenerator))))
                    .addNode(FINALIZE, node_async(report(progress, FINALIZE, new FinalizeNode())))
                    .addEdge(START, ANALYZE)
                    .addConditionalEdges(ANALYZE,
                            edge_async(state -> state.value(ReasoningStateKeys.ESCALATED, false)
                                    ? "escalate" : "plan"),
                            Map.of("escalate", FINALIZE, "plan", PLAN))
                    .addEdge(PLAN, RETRIEVE)
                    .addEdge(RETRIEVE, REFLECT)
                    .addConditionalEdges(REFLECT, edge_async(ReasoningGraph::routeAfterReflection),
                            Map.of("replan", PLAN, "generate", GENERATE, "finalize", FINALIZE))
                    .addEdge(GENERATE, VERIFY)
                    .addEdge(VERIFY, FINALIZE)
                    .addEdge(FINALIZE, END)
                    .compile(compileConfig);
        } catch (GraphStateException e) {
            throw new IllegalStateException("Failed to compile the reasoning graph", e);
        }
    }

    /**
     * Runs one reasoning request to completion. Retrieval failure is not swallowed or converted
     * into a refusal: an exception from {@link EvidenceRetriever#search} (or any other node)
     * propagates to the caller, matching the design's "retrieval unavailable fails the request"
     * policy. The same applies to model invocation failures during planning, reflection or
     * generation; only contract violations are degraded. Concurrent calls are allowed only when
     * the supplied planner, assessor, retriever and answer generator are thread-safe.
     *
     * @throws RuntimeException when retrieval, a model invocation or any other node fails
     */
    public ReasoningResult run(ReasoningRequest request) {
        return result(execute(request));
    }

    /** Last-round candidates for controlled diagnostics. Never serialize state or an unverified draft. */
    public record Inspection(ReasoningResult result, Map<String,List<String>> candidates,
                             List<String> eligible, String verification) {}

    public Inspection inspect(ReasoningRequest request) {
        OverAllState state = execute(request);
        var own = StateAccess.<String,List<EvidenceHit>>map(state,
                ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION);
        Map<String,List<String>> candidates = new LinkedHashMap<>();
        own.forEach((id,hits) -> candidates.put(id, hits.stream().map(EvidenceNumbering::key).toList()));
        var result = result(state);
        // FinalizeNode deliberately overwrites ELIGIBLE_EVIDENCE with final citations.
        // Reconstruct the pre-generation selection from the validated final assessments.
        var eligible = ReflectNode.eligibleEvidence(result.assessments());
        return new Inspection(result, Map.copyOf(candidates),
                eligible.stream().map(EvidenceNumbering::key).toList(), verification(result));
    }

    public static String verification(ReasoningResult result) {
        if (result.refusalReason() != RefusalReason.VERIFICATION_FAILED) return "NONE";
        String detail = Objects.toString(result.refusalDetail(), "");
        if (detail.startsWith("technical literal")) return "TECHNICAL_LITERAL";
        if (detail.startsWith("malformed grouping")) return "NUMBER_GROUPING";
        if (detail.contains("unsupported unit")) return "UNIT";
        if (detail.startsWith("number ")) return "VALUE_OR_UNIT";
        if (detail.startsWith("identifier ")) return "IDENTIFIER";
        if (detail.startsWith("date/time ")) return "DATE_OR_TIME";
        if (detail.contains("Chinese numeral")) return "CHINESE_QUANTITY";
        if (detail.contains("citation")) return "CITATION";
        return "OTHER";
    }

    private OverAllState execute(ReasoningRequest request) {
        return compiled.invoke(initialState(request),
                        RunnableConfig.builder().threadId("rerag-" + UUID.randomUUID()).build())
                .orElseThrow(() -> new IllegalStateException("Reasoning graph produced no state"));
    }

    private static ReasoningResult result(OverAllState state) {
        return state.value(ReasoningStateKeys.RESULT, ReasoningResult.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning graph produced no result"));
    }

    CompiledGraph compiled() {
        return compiled;
    }

    static Map<String, Object> initialState(ReasoningRequest request) {
        Objects.requireNonNull(request, "request");
        Map<String, Object> initial = new LinkedHashMap<>();
        initial.put(ReasoningStateKeys.QUESTION, request.question());
        initial.put(ReasoningStateKeys.SCOPE, request.scope());
        initial.put(ReasoningStateKeys.SUB_QUESTIONS, List.of());
        initial.put(ReasoningStateKeys.RETRIEVED_EVIDENCE, List.of());
        initial.put(ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION, Map.of());
        initial.put(ReasoningStateKeys.ASSESSMENTS, List.of());
        initial.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of());
        initial.put(ReasoningStateKeys.ROUND, 0);
        initial.put(ReasoningStateKeys.ESCALATED, false);
        initial.put(ReasoningStateKeys.DEGRADED, false);
        initial.put(ReasoningStateKeys.REFLECTION_UNAVAILABLE, false);
        initial.put(ReasoningStateKeys.ANSWER_DRAFT, "");
        initial.put(ReasoningStateKeys.ANSWER, "");
        initial.put(ReasoningStateKeys.CITATIONS, List.of());
        initial.put(ReasoningStateKeys.GENERATION_UNAVAILABLE, false);
        initial.put(ReasoningStateKeys.GENERATION_REFUSED, false);
        initial.put(ReasoningStateKeys.VERIFICATION_FAILED, false);
        initial.put(ReasoningStateKeys.REFUSAL_DETAIL, "");
        return Map.copyOf(initial);
    }

    /**
     * Reflection 之后的确定性路由，按优先级依次判断：
     * <ol>
     *   <li>评估器契约违规（REFLECTION_UNAVAILABLE）→ 直接 finalize 拒答，不再重试或生成；</li>
     *   <li>没有任何 Unanswerable/Conflict，且至少有一个 Gap，且未超过 {@link #MAX_RETRIEVAL_ROUNDS}
     *       → 回到 plan 进入下一轮补查（注意：轮次 ROUND 在 RetrieveNode 中递增，因此最多执行
     *       MAX_RETRIEVAL_ROUNDS 次检索）；</li>
     *   <li>存在阻止项（Unanswerable/Conflict）或没有 Gap → 不再补查；若
     *       {@link AnswerEligibility#ready} 通过则进入 generate，否则 finalize 拒答。</li>
     * </ol>
     * 这里只决定下一步路由，不修改任何 state；最终结果仍由 {@link FinalizeNode} 统一构造。
     */
    static String routeAfterReflection(OverAllState state) {
        if (state.value(ReasoningStateKeys.REFLECTION_UNAVAILABLE, false)) {
            return "finalize";
        }
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        List<Assessment> assessments = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        int round = state.value(ReasoningStateKeys.ROUND, 0);
        boolean blocked = assessments.stream()
                .anyMatch(assessment -> assessment instanceof Assessment.Unanswerable
                        || assessment instanceof Assessment.Conflict);
        boolean gap = assessments.stream().anyMatch(Assessment.Gap.class::isInstance);
        if (!blocked && gap && round < MAX_RETRIEVAL_ROUNDS) {
            return "replan";
        }
        if (AnswerEligibility.ready(assessments, eligible, currentEvidence(state), scope)) {
            return "generate";
        }
        return "finalize";
    }

    private static List<EvidenceHit> currentEvidence(OverAllState state) {
        return StateAccess.<String, List<EvidenceHit>>map(
                        state, ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION)
                .values().stream()
                .flatMap(List::stream)
                .distinct()
                .toList();
    }
}
