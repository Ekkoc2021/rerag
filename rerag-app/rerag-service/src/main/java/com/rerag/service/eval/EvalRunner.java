package com.rerag.service.eval;

import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Offline-testable evaluation harness over the existing reasoning pipeline. For each
 * {@link EvalCase} it builds a {@link RequestScope} through the supplied
 * {@link RequestScopeProvider} (or from the case fields plus fixed grants), runs
 * {@link ReasoningGraph#run(ReasoningRequest)}, and records one {@link EvalResult}. A per-case
 * {@link RuntimeException} is recorded as {@link EvalOutcome#ERROR} without aborting the run.
 * Only {@code RuntimeException} is caught: {@link Error} and thread interruption are not caught
 * and still propagate, and there is no per-case timeout (a hung model or retrieval call blocks
 * the run).
 *
 * <p>Offline tests wire the graph with scripted planner/assessor/generator doubles and an
 * {@link com.rerag.service.retrieval.InMemoryEvidenceIndex}; no network is touched. To exercise
 * the real model gateway with the same dataset, construct an evaluator with the Spring-wired
 * {@link ReasoningGraph} bean and a provider returning the evaluator's granted spaces, then run it
 * with {@code RERAG_LLM_BASE_URL}, {@code RERAG_LLM_API_KEY}, {@code RERAG_LLM_CHAT_MODEL} and
 * {@code RERAG_LLM_EMBEDDING_MODEL} configured. Each case is still isolated by a server-side scope
 * resolved by the caller, never by the question text.
 */
public final class EvalRunner {

    /** Builds the server-side request scope for one case, including its granted knowledge spaces. */
    @FunctionalInterface
    public interface RequestScopeProvider {
        RequestScope resolve(EvalCase evalCase);
    }

    private final ReasoningGraph graph;
    private final RequestScopeProvider scopeProvider;

    /**
     * Uses fixed evaluator grants unless a case declares its own {@code grantedSpaces}. Unconfigured
     * spaces use the open schema for effective-space resolution.
     */
    public EvalRunner(ReasoningGraph graph, Set<String> grantedSpaces) {
        this(graph, grantedSpaces, KnowledgeSpaceSchemaRegistry.openDefault());
    }

    public EvalRunner(ReasoningGraph graph, Set<String> grantedSpaces,
                      KnowledgeSpaceSchemaRegistry schemaRegistry) {
        this(graph, fixedGrantProvider(grantedSpaces, schemaRegistry));
    }

    public EvalRunner(ReasoningGraph graph, RequestScopeProvider scopeProvider) {
        this.graph = Objects.requireNonNull(graph, "graph");
        this.scopeProvider = Objects.requireNonNull(scopeProvider, "scopeProvider");
    }

    private static RequestScopeProvider fixedGrantProvider(
            Set<String> grantedSpaces, KnowledgeSpaceSchemaRegistry schemaRegistry) {
        Set<String> fixed = Set.copyOf(Objects.requireNonNull(grantedSpaces, "grantedSpaces"));
        Objects.requireNonNull(schemaRegistry, "schemaRegistry");
        return evalCase -> scopeFor(evalCase, fixed, schemaRegistry);
    }

    /**
     * 用与生产 API 相同的 schema 规则把 EvalCase 转成 RequestScope：
     * 1) 决定授权空间：case 显式给了 grantedSpaces 就替换固定授权（空集合也替换），否则用构造时的固定授权；
     * 2) 按通用维度筛选 effectiveSpaces；授权非空但没有任何空间满足 schema 时直接报错，让评估配置问题暴露；
     * 3) 若 grants 本身为空，则按“空授权”语义构造 scope（检索层会 fail-closed 返回空证据），便于评测
     *    “无权限/空授权”类用例得出拒答而不是让 runner 崩溃。
     */
    private static RequestScope scopeFor(EvalCase evalCase, Set<String> fixed,
                                         KnowledgeSpaceSchemaRegistry schemaRegistry) {
        Set<String> grants = evalCase.grantedSpaces() != null
                ? evalCase.grantedSpaces() : fixed;
        Map<String, String> dimensions = evalCase.dimensions();
        Set<String> effective = schemaRegistry.effectiveSpaces(grants, dimensions);
        if (effective.isEmpty() && !grants.isEmpty()) {
            Set<String> unknown = schemaRegistry.unknownDimensions(grants, dimensions);
            String reason = unknown.isEmpty()
                    ? "missing required dimension(s)"
                    : "unknown dimension(s): " + String.join(", ", unknown);
            throw new IllegalArgumentException(
                    "dimensions do not satisfy any granted knowledge space schema: " + reason);
        }
        Set<String> effectiveGrants = effective.isEmpty() ? grants : effective;
        Set<String> allowed = effective.isEmpty()
                ? dimensions.keySet() : schemaRegistry.allowedDimensions(effective, dimensions);
        return new RequestScope(dimensions, allowed, evalCase.asOf(), effectiveGrants);
    }

    public EvalReport run(EvalDataset dataset) {
        Objects.requireNonNull(dataset, "dataset");
        List<EvalResult> results = new ArrayList<>(dataset.cases().size());
        for (EvalCase evalCase : dataset.cases()) {
            results.add(runCase(evalCase));
        }
        return EvalReport.from(results);
    }

    public EvalResult runCase(EvalCase evalCase) {
        Objects.requireNonNull(evalCase, "evalCase");
        long startedAtNanos = System.nanoTime();
        try {
            RequestScope scope = scopeProvider.resolve(evalCase);
            ReasoningResult result =
                    graph.run(new ReasoningRequest(evalCase.question(), scope));
            return toResult(evalCase, result, elapsedMillis(startedAtNanos));
        } catch (RuntimeException failure) {
            return errorResult(evalCase, failure, elapsedMillis(startedAtNanos));
        }
    }

    private static EvalResult toResult(EvalCase evalCase, ReasoningResult result,
                                       long latencyMillis) {
        String answer = result.answer();
        boolean answerPresent = answer != null && !answer.isBlank();
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String keyword : evalCase.expectedKeywords()) {
            if (answer != null && answer.contains(keyword)) {
                matched.add(keyword);
            } else {
                missing.add(keyword);
            }
        }
        return new EvalResult(
                evalCase.id(),
                evalCase.category(),
                evalCase.shouldRefuse(),
                EvalOutcome.valueOf(result.outcome().name()),
                result.refusalReason(),
                answerPresent,
                matched,
                missing,
                citationMatched(evalCase.expectedCitationDocumentId(), result.citations()),
                evalCase.expectedCitationDocumentId(),
                refusalCorrect(evalCase, result),
                latencyMillis,
                result.degraded(),
                null);
    }

    private static boolean citationMatched(String expectedDocumentId, List<EvidenceHit> citations) {
        if (expectedDocumentId == null) {
            return true;
        }
        String prefix = expectedDocumentId + ":";
        return citations.stream().anyMatch(hit -> hit.chunkId().equals(expectedDocumentId)
                || hit.chunkId().startsWith(prefix));
    }

    private static boolean refusalCorrect(EvalCase evalCase, ReasoningResult result) {
        if (!evalCase.shouldRefuse()) {
            return result.outcome() == ReasoningOutcome.ANSWER_READY;
        }
        boolean refused = result.outcome() == ReasoningOutcome.REFUSED
                || result.outcome() == ReasoningOutcome.ESCALATED;
        boolean reasonMatches = evalCase.expectedRefusalReason() == null
                || evalCase.expectedRefusalReason() == result.refusalReason();
        return refused && reasonMatches;
    }

    private static EvalResult errorResult(EvalCase evalCase, RuntimeException failure,
                                          long latencyMillis) {
        return new EvalResult(
                evalCase.id(),
                evalCase.category(),
                evalCase.shouldRefuse(),
                EvalOutcome.ERROR,
                null,
                false,
                List.of(),
                evalCase.expectedKeywords(),
                citationMatched(evalCase.expectedCitationDocumentId(), List.of()),
                evalCase.expectedCitationDocumentId(),
                false,
                latencyMillis,
                false,
                errorMessage(failure));
    }

    private static String errorMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getName();
        }
        return failure.getClass().getSimpleName() + ": " + message;
    }

    private static long elapsedMillis(long startedAtNanos) {
        return Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
    }
}
