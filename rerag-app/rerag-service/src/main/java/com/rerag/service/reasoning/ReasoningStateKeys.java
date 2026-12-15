package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.KeyStrategy;
import java.util.Map;

/** The only state keys the reasoning nodes may read or write. */
public final class ReasoningStateKeys {

    public static final String QUESTION = "question";
    public static final String SCOPE = "scope";
    public static final String SUB_QUESTIONS = "subQuestions";
    public static final String RETRIEVED_EVIDENCE = "retrievedEvidence";
    public static final String RETRIEVED_BY_SUB_QUESTION = "retrievedBySubQuestion";
    public static final String ASSESSMENTS = "assessments";
    public static final String ROUND = "round";
    public static final String ESCALATED = "escalated";
    public static final String OUTCOME = "outcome";
    public static final String REFUSAL_REASON = "refusalReason";
    public static final String ELIGIBLE_EVIDENCE = "eligibleEvidence";
    public static final String DEGRADED = "degraded";
    public static final String DEGRADATION_REASON = "degradationReason";
    public static final String REFLECTION_UNAVAILABLE = "reflectionUnavailable";
    public static final String RESULT = "result";

    private ReasoningStateKeys() {
    }

    public static Map<String, KeyStrategy> strategies() {
        return Map.ofEntries(
                Map.entry(QUESTION, KeyStrategy.REPLACE),
                Map.entry(SCOPE, KeyStrategy.REPLACE),
                Map.entry(SUB_QUESTIONS, KeyStrategy.REPLACE),
                Map.entry(RETRIEVED_EVIDENCE, KeyStrategy.REPLACE),
                Map.entry(RETRIEVED_BY_SUB_QUESTION, KeyStrategy.REPLACE),
                Map.entry(ASSESSMENTS, KeyStrategy.REPLACE),
                Map.entry(ROUND, KeyStrategy.REPLACE),
                Map.entry(ESCALATED, KeyStrategy.REPLACE),
                Map.entry(OUTCOME, KeyStrategy.REPLACE),
                Map.entry(REFUSAL_REASON, KeyStrategy.REPLACE),
                Map.entry(ELIGIBLE_EVIDENCE, KeyStrategy.REPLACE),
                Map.entry(DEGRADED, KeyStrategy.REPLACE),
                Map.entry(DEGRADATION_REASON, KeyStrategy.REPLACE),
                Map.entry(REFLECTION_UNAVAILABLE, KeyStrategy.REPLACE),
                Map.entry(RESULT, KeyStrategy.REPLACE));
    }
}
