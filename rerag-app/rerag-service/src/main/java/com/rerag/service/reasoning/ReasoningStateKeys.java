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
    public static final String ANSWER_DRAFT = "answerDraft";
    public static final String ANSWER = "answer";
    public static final String CITATIONS = "citations";
    public static final String GENERATION_UNAVAILABLE = "generationUnavailable";
    public static final String GENERATION_REFUSED = "generationRefused";
    public static final String VERIFICATION_FAILED = "verificationFailed";
    public static final String REFUSAL_DETAIL = "refusalDetail";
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
                Map.entry(ANSWER_DRAFT, KeyStrategy.REPLACE),
                Map.entry(ANSWER, KeyStrategy.REPLACE),
                Map.entry(CITATIONS, KeyStrategy.REPLACE),
                Map.entry(GENERATION_UNAVAILABLE, KeyStrategy.REPLACE),
                Map.entry(GENERATION_REFUSED, KeyStrategy.REPLACE),
                Map.entry(VERIFICATION_FAILED, KeyStrategy.REPLACE),
                Map.entry(REFUSAL_DETAIL, KeyStrategy.REPLACE),
                Map.entry(RESULT, KeyStrategy.REPLACE));
    }
}
