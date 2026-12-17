package com.rerag.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.reasoning.RefusalReason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalReportTest {

    private static final double EPSILON = 1e-9;

    private final List<EvalResult> results = syntheticResults();

    @Test
    void computesOverallMetricsFromSyntheticResults() {
        EvalMetrics overall = EvalReport.from(results).overall();

        assertThat(overall.caseCount()).isEqualTo(8);
        assertThat(overall.answeredCount()).isEqualTo(5);
        assertThat(overall.answerCorrectRate()).isCloseTo(3.0 / 6.0, within(EPSILON));
        assertThat(overall.citationHitRate()).isCloseTo(3.0 / 5.0, within(EPSILON));
        assertThat(overall.refusalAccuracy()).isCloseTo(5.0 / 8.0, within(EPSILON));
        assertThat(overall.degradationCount()).isEqualTo(1);
        assertThat(overall.errorCount()).isEqualTo(1);
    }

    @Test
    void correctAnswerCountsButMissingKeywordDoesNot() {
        EvalReport report = EvalReport.from(results);
        EvalMetrics tariff = report.byCategory().get(EvalCategory.TARIFF);

        assertThat(tariff.answerCorrectRate()).isCloseTo(2.0 / 3.0, within(EPSILON));
        assertThat(results.get(1).missingKeywords()).containsExactly("含 10GB");
    }

    @Test
    void refusalExpectedAndGotIsCorrect() {
        EvalReport report = EvalReport.from(results);

        assertThat(results.get(2).outcome()).isEqualTo(EvalOutcome.REFUSED);
        assertThat(results.get(2).refusalCorrect()).isTrue();
        assertThat(report.byCategory().get(EvalCategory.ELIGIBILITY).refusalAccuracy())
                .isCloseTo(1.0, within(EPSILON));
    }

    @Test
    void refusalExpectedButAnsweredDropsRefusalAccuracy() {
        List<EvalResult> withoutMistake = withoutCase("refusal-but-answered");

        double withMistake = EvalReport.from(results).overall().refusalAccuracy();
        double without = EvalReport.from(withoutMistake).overall().refusalAccuracy();

        assertThat(results.get(3).refusalCorrect()).isFalse();
        assertThat(withMistake).isLessThan(without);
        assertThat(without).isCloseTo(5.0 / 7.0, within(EPSILON));
    }

    @Test
    void answeringCaseWronglyRefusedDropsBothRates() {
        List<EvalResult> withoutMistake = withoutCase("answered-but-refused");

        EvalReport withMistake = EvalReport.from(results);
        EvalMetrics without = EvalReport.from(withoutMistake).overall();

        assertThat(results.get(4).refusalCorrect()).isFalse();
        assertThat(withMistake.overall().refusalAccuracy()).isLessThan(without.refusalAccuracy());
        assertThat(withMistake.overall().answerCorrectRate())
                .isLessThan(without.answerCorrectRate());
        assertThat(without.refusalAccuracy()).isCloseTo(5.0 / 7.0, within(EPSILON));
        assertThat(without.answerCorrectRate()).isCloseTo(3.0 / 5.0, within(EPSILON));
    }

    @Test
    void citationMismatchLowersCitationHitRate() {
        List<EvalResult> withoutMismatch = withoutCase("citation-mismatch");
        EvalMetrics tariff = EvalReport.from(results).byCategory().get(EvalCategory.TARIFF);

        assertThat(results.get(5).citationMatched()).isFalse();
        assertThat(tariff.citationHitRate()).isCloseTo(2.0 / 3.0, within(EPSILON));
        assertThat(EvalReport.from(results).overall().citationHitRate())
                .isLessThan(EvalReport.from(withoutMismatch).overall().citationHitRate());
    }

    @Test
    void errorCaseIsCountedAsError() {
        EvalReport report = EvalReport.from(results);
        EvalResult error = results.get(6);

        assertThat(error.outcome()).isEqualTo(EvalOutcome.ERROR);
        assertThat(report.overall().errorCount()).isEqualTo(1);
        assertThat(report.byCategory().get(EvalCategory.ERROR_CODE).errorCount()).isEqualTo(1);
    }

    @Test
    void degradedCaseIsCountedAsDegraded() {
        EvalReport report = EvalReport.from(results);
        EvalResult degraded = results.get(7);

        assertThat(degraded.degraded()).isTrue();
        assertThat(degraded.outcome()).isEqualTo(EvalOutcome.ANSWER_READY);
        assertThat(report.overall().degradationCount()).isEqualTo(1);
        assertThat(report.byCategory().get(EvalCategory.BUSINESS_RULE).degradationCount())
                .isEqualTo(1);
    }

    @Test
    void categoryBreakdownMatchesSyntheticResults() {
        EvalReport report = EvalReport.from(results);

        assertThat(report.byCategory()).containsOnlyKeys(
                EvalCategory.TARIFF, EvalCategory.ELIGIBILITY, EvalCategory.ERROR_CODE,
                EvalCategory.BUSINESS_RULE);
        assertThat(report.byCategory().get(EvalCategory.TARIFF))
                .isEqualTo(new EvalMetrics(3, 3, 2.0 / 3.0, 2.0 / 3.0, 1.0, 0, 0));
        assertThat(report.byCategory().get(EvalCategory.ELIGIBILITY))
                .isEqualTo(new EvalMetrics(1, 0, 0.0, 0.0, 1.0, 0, 0));
        assertThat(report.byCategory().get(EvalCategory.ERROR_CODE))
                .isEqualTo(new EvalMetrics(2, 1, 0.0, 0.0, 0.0, 0, 1));
        assertThat(report.byCategory().get(EvalCategory.BUSINESS_RULE))
                .isEqualTo(new EvalMetrics(2, 1, 0.5, 1.0, 0.5, 1, 0));
    }

    @Test
    void constructorNormalizesByCategoryToEnumDeclarationOrder() {
        EvalMetrics metrics = new EvalMetrics(0, 0, 0.0, 0.0, 0.0, 0, 0);
        Map<EvalCategory, EvalMetrics> outOfOrder = new LinkedHashMap<>();
        outOfOrder.put(EvalCategory.BUSINESS_RULE, metrics);
        outOfOrder.put(EvalCategory.ERROR_CODE, metrics);
        outOfOrder.put(EvalCategory.TARIFF, metrics);

        EvalReport report = new EvalReport(metrics, outOfOrder, List.of());

        assertThat(report.byCategory().keySet()).containsExactly(
                EvalCategory.TARIFF, EvalCategory.ERROR_CODE, EvalCategory.BUSINESS_RULE);
    }

    @Test
    void emptyResultsProduceZeroRatesWithoutDivisionErrors() {
        EvalReport report = EvalReport.from(List.of());

        assertThat(report.overall()).isEqualTo(new EvalMetrics(0, 0, 0.0, 0.0, 0.0, 0, 0));
        assertThat(report.byCategory()).isEmpty();
        assertThat(report.results()).isEmpty();
    }

    @Test
    void reportJsonRoundTripsAndKeepsStableFieldOrder() throws IOException {
        EvalReport report = EvalReport.from(results);

        String json = EvalReportWriter.toJson(report);

        assertThat(EvalReportWriter.toJson(report)).isEqualTo(json);
        assertFieldOrder(json, "overall", "byCategory", "results");
        assertFieldOrder(json, "caseCount", "answeredCount", "answerCorrectRate",
                "citationHitRate", "refusalAccuracy", "degradationCount", "errorCount");
        assertFieldOrder(json, "caseId", "category", "shouldRefuse", "outcome", "refusalReason",
                "answerPresent", "matchedKeywords", "missingKeywords", "citationMatched",
                "expectedCitationDocumentId", "refusalCorrect", "latencyMillis", "degraded",
                "error");
        assertFieldOrder(json, "\"TARIFF\"", "\"ELIGIBILITY\"", "\"ERROR_CODE\"",
                "\"BUSINESS_RULE\"");

        EvalReport parsed = new ObjectMapper().readValue(json, EvalReport.class);
        assertThat(parsed).isEqualTo(report);
        assertThat(EvalReportWriter.toJson(parsed)).isEqualTo(json);
    }

    @Test
    void writesTheReportToAFile(@TempDir Path directory) throws IOException {
        EvalReport report = EvalReport.from(results);
        Path file = directory.resolve("nested/eval-report.json");

        EvalReportWriter.write(report, file);

        assertThat(Files.readString(file)).isEqualTo(EvalReportWriter.toJson(report));
    }

    @Test
    void preservesResultOrder() {
        List<EvalResult> reversed = new ArrayList<>(results);
        java.util.Collections.reverse(reversed);

        EvalReport report = EvalReport.from(reversed);

        assertThat(report.results()).extracting(EvalResult::caseId)
                .containsExactlyElementsOf(reversed.stream().map(EvalResult::caseId).toList());
    }

    private List<EvalResult> withoutCase(String caseId) {
        return results.stream().filter(result -> !result.caseId().equals(caseId)).toList();
    }

    private static void assertFieldOrder(String json, String... fields) {
        int previous = -1;
        for (String field : fields) {
            String token = field.startsWith("\"") ? field : "\"" + field + "\"";
            int index = json.indexOf(token);
            assertThat(index).as("field %s present", token).isGreaterThanOrEqualTo(0);
            assertThat(index).as("field %s after previous", token).isGreaterThan(previous);
            previous = index;
        }
    }

    /** Eight synthetic results covering every metric branch. */
    private static List<EvalResult> syntheticResults() {
        return List.of(
                // 1. Correct tariff answer.
                result("correct-answer", EvalCategory.TARIFF, false, EvalOutcome.ANSWER_READY,
                        null, List.of("30 GEL"), List.of(), "doc-1", true, true, false, null),
                // 2. Answered but one expected keyword is missing: not answer-correct.
                result("wrong-keyword", EvalCategory.TARIFF, false, EvalOutcome.ANSWER_READY,
                        null, List.of("30 GEL"), List.of("含 10GB"), "doc-1", true, true, false,
                        null),
                // 3. Refusal expected and received with the matching reason.
                result("refusal-ok", EvalCategory.ELIGIBILITY, true, EvalOutcome.REFUSED,
                        RefusalReason.NO_EVIDENCE, List.of(), List.of(), null, true, true, false,
                        null),
                // 4. Refusal expected but answered: refusal accuracy must drop.
                result("refusal-but-answered", EvalCategory.ERROR_CODE, true,
                        EvalOutcome.ANSWER_READY, null, List.of(), List.of(), null, true, false,
                        false, null),
                // 5. Answer expected but wrongly refused.
                result("answered-but-refused", EvalCategory.BUSINESS_RULE, false,
                        EvalOutcome.REFUSED, RefusalReason.NO_EVIDENCE, List.of(),
                        List.of("次日生效"), null, true, false, false, null),
                // 6. Answered with the wrong citation document.
                result("citation-mismatch", EvalCategory.TARIFF, false, EvalOutcome.ANSWER_READY,
                        null, List.of(), List.of(), "doc-2", false, true, false, null),
                // 7. Case blew up: counted as an error, not an answer or refusal.
                result("error-case", EvalCategory.ERROR_CODE, false, EvalOutcome.ERROR, null,
                        List.of(), List.of("余额不足"), "doc-3", false, false, false,
                        "ModelInvocationException: model down"),
                // 8. Degraded but still verified answer.
                result("degraded-answer", EvalCategory.BUSINESS_RULE, false,
                        EvalOutcome.ANSWER_READY, null, List.of("次日生效"), List.of(), "doc-4",
                        true, true, true, null));
    }

    private static EvalResult result(String caseId, EvalCategory category, boolean shouldRefuse,
                                     EvalOutcome outcome, RefusalReason refusalReason,
                                     List<String> matchedKeywords, List<String> missingKeywords,
                                     String expectedCitationDocumentId, boolean citationMatched,
                                     boolean refusalCorrect, boolean degraded, String error) {
        return new EvalResult(caseId, category, shouldRefuse, outcome, refusalReason,
                outcome == EvalOutcome.ANSWER_READY, matchedKeywords, missingKeywords,
                citationMatched, expectedCitationDocumentId, refusalCorrect, 12L, degraded, error);
    }
}
