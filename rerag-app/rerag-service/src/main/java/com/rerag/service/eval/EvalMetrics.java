package com.rerag.service.eval;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;
import java.util.Objects;

/**
 * Metrics for a group of evaluation results.
 *
 * <ul>
 *   <li>{@code caseCount}: all cases in the group, including errors and expected refusals.</li>
 *   <li>{@code answeredCount}: cases with outcome {@link EvalOutcome#ANSWER_READY}.</li>
 *   <li>{@code answerCorrectRate}: answered and every expected keyword present, divided by cases
 *       that are not expected to refuse (errors count in the denominator as incorrect).</li>
 *   <li>{@code citationHitRate}: cases whose expected citation document matched, divided by cases
 *       that declare an expected citation document.</li>
 *   <li>{@code refusalAccuracy}: cases with correct refusal disposition divided by all cases.
 *       Expected refusals must be {@code REFUSED}/{@code ESCALATED} with a matching reason when
 *       one is declared; answer cases must not be refused or escalated.</li>
 *   <li>{@code degradationCount}: cases whose reasoning run degraded.</li>
 *   <li>{@code errorCount}: cases whose reasoning run threw and were recorded as errors.</li>
 * </ul>
 *
 * Every rate is {@code 0.0} when its denominator is empty.
 */
@JsonPropertyOrder({"caseCount", "answeredCount", "answerCorrectRate", "citationHitRate",
        "refusalAccuracy", "degradationCount", "errorCount"})
public record EvalMetrics(int caseCount, int answeredCount, double answerCorrectRate,
                          double citationHitRate, double refusalAccuracy, int degradationCount,
                          int errorCount) {

    public EvalMetrics {
        if (caseCount < 0 || answeredCount < 0 || degradationCount < 0 || errorCount < 0) {
            throw new IllegalArgumentException("metric counts must not be negative");
        }
    }

    public static EvalMetrics from(List<EvalResult> results) {
        Objects.requireNonNull(results, "results");
        int caseCount = results.size();
        int answeredCount = 0;
        int answerDenominator = 0;
        int answerCorrect = 0;
        int citationDenominator = 0;
        int citationHits = 0;
        int refusalCorrect = 0;
        int degradationCount = 0;
        int errorCount = 0;
        for (EvalResult result : results) {
            if (result.outcome() == EvalOutcome.ANSWER_READY) {
                answeredCount++;
            }
            if (!result.shouldRefuse()) {
                answerDenominator++;
                if (result.outcome() == EvalOutcome.ANSWER_READY
                        && result.missingKeywords().isEmpty()) {
                    answerCorrect++;
                }
            }
            if (result.expectedCitationDocumentId() != null) {
                citationDenominator++;
                if (result.citationMatched()) {
                    citationHits++;
                }
            }
            if (result.refusalCorrect()) {
                refusalCorrect++;
            }
            if (result.degraded()) {
                degradationCount++;
            }
            if (result.outcome() == EvalOutcome.ERROR) {
                errorCount++;
            }
        }
        return new EvalMetrics(
                caseCount,
                answeredCount,
                rate(answerCorrect, answerDenominator),
                rate(citationHits, citationDenominator),
                rate(refusalCorrect, caseCount),
                degradationCount,
                errorCount);
    }

    private static double rate(int numerator, int denominator) {
        return denominator == 0 ? 0.0 : (double) numerator / denominator;
    }
}
