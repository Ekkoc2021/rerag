package com.rerag.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.reasoning.AnswerDraft;
import com.rerag.service.reasoning.AnswerGenerator;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.EvidenceAssessor;
import com.rerag.service.reasoning.LlmResponseException;
import com.rerag.service.reasoning.ModelInvocationException;
import com.rerag.service.reasoning.QueryPlanner;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.reasoning.SubQuestion;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EvalRunnerTest {

    private static final double EPSILON = 1e-9;
    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant VALID_FROM = Instant.parse("2026-05-01T00:00:00Z");
    private static final Set<String> RETAIL = Set.of("retail");

    @Test
    void runsTheSyntheticTelecomDatasetThroughTheRealGraph() throws Exception {
        Path datasetPath = Path.of(Objects.requireNonNull(
                getClass().getResource("/eval/synthetic-telecom-eval.json")).toURI());
        EvalDataset dataset = EvalDataset.load(datasetPath);
        EvalRunner runner = happyPathRunner();

        EvalReport report = runner.run(dataset);

        assertThat(report.results()).extracting(EvalResult::caseId).containsExactly(
                "tariff-shop-a", "eligibility-id", "error-code-62001", "rule-activation",
                "refuse-complaint");
        assertThat(report.results()).extracting(EvalResult::outcome).containsExactly(
                EvalOutcome.ANSWER_READY, EvalOutcome.ANSWER_READY, EvalOutcome.ANSWER_READY,
                EvalOutcome.ANSWER_READY, EvalOutcome.ESCALATED);
        assertThat(report.results().subList(0, 4)).allSatisfy(result -> {
            assertThat(result.answerPresent()).isTrue();
            assertThat(result.citationMatched()).isTrue();
            assertThat(result.refusalCorrect()).isTrue();
            assertThat(result.missingKeywords()).isEmpty();
            assertThat(result.degraded()).isFalse();
            assertThat(result.error()).isNull();
            assertThat(result.latencyMillis()).isGreaterThanOrEqualTo(0);
        });
        assertThat(report.results().get(0).matchedKeywords()).containsExactly("30 GEL");
        assertThat(report.results().get(3).matchedKeywords()).containsExactly("次日生效");
        EvalResult refusal = report.results().get(4);
        assertThat(refusal.refusalReason()).isEqualTo(RefusalReason.OUT_OF_SCOPE);
        assertThat(refusal.answerPresent()).isFalse();
        assertThat(refusal.refusalCorrect()).isTrue();

        EvalMetrics overall = report.overall();
        assertThat(overall.caseCount()).isEqualTo(5);
        assertThat(overall.answeredCount()).isEqualTo(4);
        assertThat(overall.answerCorrectRate()).isCloseTo(1.0, within(EPSILON));
        assertThat(overall.citationHitRate()).isCloseTo(1.0, within(EPSILON));
        assertThat(overall.refusalAccuracy()).isCloseTo(1.0, within(EPSILON));
        assertThat(overall.degradationCount()).isZero();
        assertThat(overall.errorCount()).isZero();
        assertThat(report.byCategory().keySet()).containsExactly(
                EvalCategory.TARIFF, EvalCategory.ELIGIBILITY, EvalCategory.ERROR_CODE,
                EvalCategory.BUSINESS_RULE);
        assertThat(report.byCategory().get(EvalCategory.TARIFF).caseCount()).isEqualTo(1);
        assertThat(report.byCategory().get(EvalCategory.BUSINESS_RULE).caseCount()).isEqualTo(2);
        assertThat(report.byCategory().get(EvalCategory.BUSINESS_RULE).refusalAccuracy())
                .isCloseTo(1.0, within(EPSILON));
    }

    @Test
    void reportsWrongKeywordCitationMismatchDegradationAndErrorsWithoutAborting() {
        String json = """
                [
                  {"id":"wrong-keyword","category":"TARIFF","question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["30 GEL","含 10GB"],"expectedCitationDocumentId":"tariff-doc"},
                  {"id":"model-failure","category":"ERROR_CODE","question":"触发模型异常",
                   "dimensions":{"product":"A","region":"GE","channel":"web"},"asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["余额不足"],"expectedCitationDocumentId":"error-code-doc"},
                  {"id":"citation-mismatch","category":"ELIGIBILITY","question":"办理 A 套餐需要什么条件？",
                   "dimensions":{"product":"A","region":"GE","channel":"app"},"asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["实名登记"],"expectedCitationDocumentId":"other-doc"},
                  {"id":"degraded-rule","category":"BUSINESS_RULE","question":"A 套餐什么时候生效？",
                   "dimensions":{"product":"A","region":"GE","channel":"hotline"},"asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["次日生效"],"expectedCitationDocumentId":"rule-doc"}
                ]
                """;
        InMemoryEvidenceIndex index = seededIndex();
        QueryPlanner planner = (question, scope, supplemental) -> {
            if (question.equals("A 套餐什么时候生效？")) {
                throw new LlmResponseException("empty plan");
            }
            return singleSubQuestion(question, scope);
        };
        AnswerGenerator generator = (question, evidence) -> {
            if (question.equals("触发模型异常")) {
                throw new ModelInvocationException("model down", new IllegalStateException("gateway"));
            }
            return telecomAnswer(question, evidence);
        };
        EvalRunner runner = new EvalRunner(
                new ReasoningGraph(planner, sufficientWhenPresent(), index, generator), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::caseId).containsExactly(
                "wrong-keyword", "model-failure", "citation-mismatch", "degraded-rule");

        EvalResult wrongKeyword = report.results().get(0);
        assertThat(wrongKeyword.outcome()).isEqualTo(EvalOutcome.ANSWER_READY);
        assertThat(wrongKeyword.matchedKeywords()).containsExactly("30 GEL");
        assertThat(wrongKeyword.missingKeywords()).containsExactly("含 10GB");
        assertThat(wrongKeyword.citationMatched()).isTrue();
        assertThat(wrongKeyword.refusalCorrect()).isTrue();

        EvalResult error = report.results().get(1);
        assertThat(error.outcome()).isEqualTo(EvalOutcome.ERROR);
        assertThat(error.error()).contains("model down");
        assertThat(error.answerPresent()).isFalse();
        assertThat(error.matchedKeywords()).isEmpty();
        assertThat(error.missingKeywords()).containsExactly("余额不足");
        assertThat(error.citationMatched()).isFalse();
        assertThat(error.refusalCorrect()).isFalse();
        assertThat(error.degraded()).isFalse();
        assertThat(error.refusalReason()).isNull();

        EvalResult citationMismatch = report.results().get(2);
        assertThat(citationMismatch.outcome()).isEqualTo(EvalOutcome.ANSWER_READY);
        assertThat(citationMismatch.matchedKeywords()).containsExactly("实名登记");
        assertThat(citationMismatch.citationMatched()).isFalse();
        assertThat(citationMismatch.refusalCorrect()).isTrue();

        EvalResult degraded = report.results().get(3);
        assertThat(degraded.outcome()).isEqualTo(EvalOutcome.ANSWER_READY);
        assertThat(degraded.degraded()).isTrue();
        assertThat(degraded.matchedKeywords()).containsExactly("次日生效");
        assertThat(degraded.citationMatched()).isTrue();

        EvalMetrics overall = report.overall();
        assertThat(overall.caseCount()).isEqualTo(4);
        assertThat(overall.answeredCount()).isEqualTo(3);
        assertThat(overall.answerCorrectRate()).isCloseTo(2.0 / 4.0, within(EPSILON));
        assertThat(overall.citationHitRate()).isCloseTo(2.0 / 4.0, within(EPSILON));
        assertThat(overall.refusalAccuracy()).isCloseTo(3.0 / 4.0, within(EPSILON));
        assertThat(overall.degradationCount()).isEqualTo(1);
        assertThat(overall.errorCount()).isEqualTo(1);

        assertThat(report.byCategory().get(EvalCategory.TARIFF))
                .isEqualTo(new EvalMetrics(1, 1, 0.0, 1.0, 1.0, 0, 0));
        assertThat(report.byCategory().get(EvalCategory.ERROR_CODE))
                .isEqualTo(new EvalMetrics(1, 0, 0.0, 0.0, 0.0, 0, 1));
        assertThat(report.byCategory().get(EvalCategory.ELIGIBILITY))
                .isEqualTo(new EvalMetrics(1, 1, 1.0, 0.0, 1.0, 0, 0));
        assertThat(report.byCategory().get(EvalCategory.BUSINESS_RULE))
                .isEqualTo(new EvalMetrics(1, 1, 1.0, 1.0, 1.0, 1, 0));
    }

    @Test
    void checksTheOptionalExpectedRefusalReason() {
        String json = """
                [
                  {"id":"wrong-reason","category":"BUSINESS_RULE","question":"我要投诉并索赔合同损失",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                   "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"},
                  {"id":"any-refusal","category":"BUSINESS_RULE","question":"我要投诉",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                   "shouldRefuse":true}
                ]
                """;
        EvalRunner runner = new EvalRunner(new ReasoningGraph((question, scope, supplemental) -> {
            throw new AssertionError("planner must not run for an escalated question");
        }, (subQuestion, evidence) -> {
            throw new AssertionError("assessor must not run for an escalated question");
        }, seededIndex(), (question, evidence) -> {
            throw new AssertionError("generator must not run for an escalated question");
        }), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::outcome)
                .containsExactly(EvalOutcome.ESCALATED, EvalOutcome.ESCALATED);
        assertThat(report.results()).extracting(EvalResult::refusalReason)
                .containsExactly(RefusalReason.OUT_OF_SCOPE, RefusalReason.OUT_OF_SCOPE);
        assertThat(report.results().get(0).refusalCorrect()).isFalse();
        assertThat(report.results().get(1).refusalCorrect()).isTrue();
        assertThat(report.overall().refusalAccuracy()).isCloseTo(0.5, within(EPSILON));
    }

    @Test
    void buildsScopesFromCaseFieldsAndFixedOrCaseProvidedGrants() {
        String json = """
                [
                  {"id":"fixed-grants","category":"TARIFF","question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                   "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"},
                  {"id":"case-grants","category":"TARIFF","question":"A 套餐月费是多少？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                   "grantedSpaces":["case-space"],
                   "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"}
                ]
                """;
        List<RequestScope> seenScopes = new ArrayList<>();
        QueryPlanner planner = (question, scope, supplemental) -> {
            seenScopes.add(scope);
            return singleSubQuestion(question, scope);
        };
        EvidenceAssessor noEvidence = (subQuestion, evidence) ->
                new Assessment.Unanswerable("no evidence");
        AnswerGenerator unused = (question, evidence) -> {
            throw new AssertionError("generator must not run without sufficient evidence");
        };
        ReasoningGraph graph = new ReasoningGraph(planner, noEvidence, seededIndex(), unused);

        EvalReport report = new EvalRunner(graph, RETAIL).run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::outcome)
                .containsExactly(EvalOutcome.REFUSED, EvalOutcome.REFUSED);
        assertThat(report.overall().refusalAccuracy()).isCloseTo(1.0, within(EPSILON));
        assertThat(seenScopes).hasSize(2);
        assertThat(seenScopes.get(0)).isEqualTo(
                new RequestScope(Map.of("product", "A", "region", "GE", "channel", "shop"),
                        AS_OF, Set.of("retail")));
        assertThat(seenScopes.get(1)).isEqualTo(
                new RequestScope(Map.of("product", "A", "region", "GE", "channel", "shop"),
                        AS_OF, Set.of("case-space")));
    }

    @Test
    void acceptsACustomRequestScopeProvider() {
        String json = """
                [{"id":"provided","category":"TARIFF","question":"A 套餐在营业厅办理多少钱？",
                  "dimensions":{"product":"B","region":"GE","channel":"web"},"asOf":"2026-06-01T00:00:00Z",
                  "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"}]
                """;
        List<String> providerCalls = new ArrayList<>();
        List<RequestScope> seenScopes = new ArrayList<>();
        QueryPlanner planner = (question, scope, supplemental) -> {
            seenScopes.add(scope);
            return singleSubQuestion(question, scope);
        };
        EvidenceAssessor noEvidence = (subQuestion, evidence) ->
                new Assessment.Unanswerable("no evidence");
        ReasoningGraph graph = new ReasoningGraph(planner, noEvidence, seededIndex(),
                (question, evidence) -> {
                    throw new AssertionError("generator must not run");
                });
        EvalRunner runner = new EvalRunner(graph, evalCase -> {
            providerCalls.add(evalCase.id());
            return new RequestScope(evalCase.dimensions(), evalCase.asOf(),
                    Set.of("provided"));
        });

        runner.run(EvalDataset.fromJson(json));

        assertThat(providerCalls).containsExactly("provided");
        assertThat(seenScopes).containsExactly(
                new RequestScope(Map.of("product", "B", "region", "GE", "channel", "web"),
                        AS_OF, Set.of("provided")));
    }

    @Test
    void shouldAnswerCaseThatIsEscalatedLosesCorrectness() {
        String json = """
                [{"id":"escalated-answer-case","category":"BUSINESS_RULE",
                  "question":"我要投诉并索赔合同损失",
                  "dimensions":{"product":"A","region":"GE","channel":"shop"},"asOf":"2026-06-01T00:00:00Z",
                  "expectedKeywords":["次日生效"],"expectedCitationDocumentId":"rule-doc"}]
                """;
        EvalRunner runner = new EvalRunner(new ReasoningGraph((question, scope, supplemental) -> {
            throw new AssertionError("planner must not run for an escalated question");
        }, (subQuestion, evidence) -> {
            throw new AssertionError("assessor must not run for an escalated question");
        }, seededIndex(), (question, evidence) -> {
            throw new AssertionError("generator must not run for an escalated question");
        }), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        EvalResult result = report.results().get(0);
        assertThat(result.outcome()).isEqualTo(EvalOutcome.ESCALATED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.OUT_OF_SCOPE);
        assertThat(result.refusalCorrect()).isFalse();
        assertThat(result.answerPresent()).isFalse();
        assertThat(result.matchedKeywords()).isEmpty();
        assertThat(result.missingKeywords()).containsExactly("次日生效");
        assertThat(result.citationMatched()).isFalse();
        assertThat(report.overall().answeredCount()).isZero();
        assertThat(report.overall().answerCorrectRate()).isCloseTo(0.0, within(EPSILON));
        assertThat(report.overall().citationHitRate()).isCloseTo(0.0, within(EPSILON));
        assertThat(report.overall().refusalAccuracy()).isCloseTo(0.0, within(EPSILON));
    }

    @Test
    void expectedRefusalThatErrorsIsIncorrectAndMissingCitationExpectationMatches() {
        String json = """
                [{"id":"refusal-error","category":"ERROR_CODE","question":"触发模型异常",
                  "dimensions":{"product":"A","region":"GE","channel":"web"},"asOf":"2026-06-01T00:00:00Z",
                  "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"}]
                """;
        QueryPlanner planner = (question, scope, supplemental) ->
                singleSubQuestion(question, scope);
        AnswerGenerator failing = (question, evidence) -> {
            throw new ModelInvocationException("model down", new IllegalStateException("gateway"));
        };
        EvalRunner runner = new EvalRunner(new ReasoningGraph(
                planner, sufficientWhenPresent(), seededIndex(), failing), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        EvalResult result = report.results().get(0);
        assertThat(result.outcome()).isEqualTo(EvalOutcome.ERROR);
        assertThat(result.shouldRefuse()).isTrue();
        assertThat(result.refusalCorrect()).isFalse();
        assertThat(result.error()).contains("model down");
        assertThat(result.expectedCitationDocumentId()).isNull();
        assertThat(result.citationMatched()).isTrue();
        assertThat(report.overall().errorCount()).isEqualTo(1);
        assertThat(report.overall().refusalAccuracy()).isCloseTo(0.0, within(EPSILON));
        assertThat(report.overall().answerCorrectRate()).isCloseTo(0.0, within(EPSILON));
    }

    @Test
    void citationMatchingRequiresExactChunkIdOrDocumentColonPrefix() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        index.upsert(chunk("doc-1x:c1", "A 套餐在营业厅的月费为 30 GEL。",
                "营业厅资费#p1-L1-L1", "shop"));
        QueryPlanner planner = (question, scope, supplemental) ->
                singleSubQuestion(question, scope);
        AnswerGenerator generator = (question, evidence) -> new AnswerDraft.Answered(
                "A 套餐在营业厅的月费为 30 GEL [e1]。", List.of(evidence.get(0)));
        String json = """
                [
                  {"id":"negative-boundary","category":"TARIFF",
                   "question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["30 GEL"],"expectedCitationDocumentId":"doc-1"},
                  {"id":"document-prefix","category":"TARIFF",
                   "question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["30 GEL"],"expectedCitationDocumentId":"doc-1x"},
                  {"id":"exact-chunk-id","category":"TARIFF",
                   "question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["30 GEL"],"expectedCitationDocumentId":"doc-1x:c1"}
                ]
                """;
        EvalRunner runner = new EvalRunner(new ReasoningGraph(
                planner, sufficientWhenPresent(), index, generator), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::outcome)
                .containsOnly(EvalOutcome.ANSWER_READY);
        assertThat(report.results()).extracting(EvalResult::caseId)
                .containsExactly("negative-boundary", "document-prefix", "exact-chunk-id");
        assertThat(report.results()).extracting(EvalResult::citationMatched)
                .containsExactly(false, true, true);
        assertThat(report.overall().citationHitRate()).isCloseTo(2.0 / 3.0, within(EPSILON));
    }

    @Test
    void emptyGrantedSpacesOverridesFixedGrantsAndFailsClosed() {
        String json = """
                [{"id":"empty-grants","category":"TARIFF",
                  "question":"A 套餐在营业厅办理多少钱？",
                  "dimensions":{"product":"A","region":"GE","channel":"shop"},
                  "asOf":"2026-06-01T00:00:00Z",
                  "grantedSpaces":[],
                  "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"}]
                """;
        List<RequestScope> seenScopes = new ArrayList<>();
        QueryPlanner planner = (question, scope, supplemental) -> {
            seenScopes.add(scope);
            return singleSubQuestion(question, scope);
        };
        EvalRunner runner = new EvalRunner(new ReasoningGraph(
                planner, sufficientWhenPresent(), seededIndex(), EvalRunnerTest::telecomAnswer),
                RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        EvalResult result = report.results().get(0);
        assertThat(result.outcome()).isEqualTo(EvalOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.refusalCorrect()).isTrue();
        assertThat(seenScopes).hasSize(1);
        assertThat(seenScopes.get(0).grantedSpaces()).isEmpty();
    }

    @Test
    void appliesEachCasesAsOfToRetrieval() {
        Instant asOfInWindow = Instant.parse("2026-06-01T00:00:00Z");
        Instant asOfExpired = Instant.parse("2026-08-01T00:00:00Z");
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        EvidenceHit hit = new EvidenceHit("tariff-doc:c1", 1, "营业厅资费#p1-L1-L1",
                "A 套餐在营业厅的月费为 30 GEL。",
                Map.of("product", "A", "region", "GE", "channel", "shop"), VALID_FROM,
                Instant.parse("2026-07-01T00:00:00Z"), TrustLevel.OFFICIAL);
        index.upsert(new IndexedChunk(hit, "retail"));
        List<RequestScope> seenScopes = new ArrayList<>();
        QueryPlanner planner = (question, scope, supplemental) -> {
            seenScopes.add(scope);
            return singleSubQuestion(question, scope);
        };
        String json = """
                [
                  {"id":"in-window","category":"TARIFF",
                   "question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "asOf":"2026-06-01T00:00:00Z",
                   "expectedKeywords":["30 GEL"],"expectedCitationDocumentId":"tariff-doc"},
                  {"id":"after-window","category":"TARIFF",
                   "question":"A 套餐在营业厅办理多少钱？",
                   "dimensions":{"product":"A","region":"GE","channel":"shop"},
                   "asOf":"2026-08-01T00:00:00Z",
                   "shouldRefuse":true,"expectedRefusalReason":"NO_EVIDENCE"}
                ]
                """;
        EvalRunner runner = new EvalRunner(new ReasoningGraph(
                planner, sufficientWhenPresent(), index, EvalRunnerTest::telecomAnswer), RETAIL);

        EvalReport report = runner.run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::outcome)
                .containsExactly(EvalOutcome.ANSWER_READY, EvalOutcome.REFUSED);
        assertThat(report.results().get(1).refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(seenScopes).extracting(RequestScope::asOf)
                .containsExactly(asOfInWindow, asOfExpired);
        assertThat(report.overall().refusalAccuracy()).isCloseTo(1.0, within(EPSILON));
    }

    @Test
    void runsTravelCaseWithGenericDimensionsAndEffectiveScope() {
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("travel", new SpaceDefinition(
                        List.of("city", "employeeLevel", "expenseType"),
                        List.of("city", "employeeLevel")))));
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        index.upsert(new IndexedChunk(new EvidenceHit("travel-doc:c1", 1, "差旅制度#住宿",
                "Tbilisi 正式员工住宿每晚上限为 600 元。",
                Map.of("city", "Tbilisi", "employeeLevel", "gold", "expenseType", "hotel"),
                VALID_FROM, null, TrustLevel.OFFICIAL), "travel"));
        List<RequestScope> seenScopes = new ArrayList<>();
        QueryPlanner planner = (question, scope, supplemental) -> {
            seenScopes.add(scope);
            return List.of(new SubQuestion("q1", question, new EvidenceQuery.Request(
                    question, scope.dimensions(), scope.asOf(), 5)));
        };
        AnswerGenerator generator = (question, evidence) -> new AnswerDraft.Answered(
                "住宿每晚上限为 600 元 [e1]。", List.of(evidence.get(0)));
        String json = """
                [{"id":"travel-hotel","category":"TARIFF",
                  "question":"Tbilisi 正式员工住宿每晚上限多少？",
                  "dimensions":{"city":"Tbilisi","employeeLevel":"gold"},
                  "asOf":"2026-06-01T00:00:00Z",
                  "expectedKeywords":["600 元"],"expectedCitationDocumentId":"travel-doc",
                  "grantedSpaces":["travel"]}]
                """;

        EvalReport report = new EvalRunner(new ReasoningGraph(
                planner, sufficientWhenPresent(), index, generator),
                Set.of("travel"), registry).run(EvalDataset.fromJson(json));

        assertThat(report.results()).singleElement().satisfies(result -> {
            assertThat(result.outcome()).isEqualTo(EvalOutcome.ANSWER_READY);
            assertThat(result.answerPresent()).isTrue();
            assertThat(result.citationMatched()).isTrue();
            assertThat(result.missingKeywords()).isEmpty();
            assertThat(result.error()).isNull();
        });
        assertThat(seenScopes).singleElement().satisfies(scope -> {
            assertThat(scope.dimensions()).containsEntry("city", "Tbilisi");
            assertThat(scope.grantedSpaces()).containsExactly("travel");
            assertThat(scope.allowedDimensions())
                    .contains("expenseType").doesNotContain("product");
        });
    }

    @Test
    void unsatisfiedDimensionsMarkTheCaseAsErrorWithoutRunningTheGraph() {
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("travel", new SpaceDefinition(
                        List.of("city", "employeeLevel", "expenseType"),
                        List.of("city", "employeeLevel")))));
        AtomicInteger graphCalls = new AtomicInteger();
        QueryPlanner planner = (question, scope, supplemental) -> {
            graphCalls.incrementAndGet();
            throw new AssertionError("graph must not run for an invalid scope");
        };
        EvidenceAssessor assessor = (subQuestion, evidence) -> {
            throw new AssertionError("graph must not run for an invalid scope");
        };
        AnswerGenerator generator = (question, evidence) -> {
            throw new AssertionError("graph must not run for an invalid scope");
        };
        ReasoningGraph graph = new ReasoningGraph(planner, assessor,
                new InMemoryEvidenceIndex(), generator);
        String json = """
                [
                  {"id":"unknown-dimension","category":"TARIFF","question":"q1",
                   "dimensions":{"city":"Tbilisi","unknown":"x"},
                   "asOf":"2026-06-01T00:00:00Z","shouldRefuse":true},
                  {"id":"missing-required","category":"TARIFF","question":"q2",
                   "dimensions":{"city":"Tbilisi"},
                   "asOf":"2026-06-01T00:00:00Z","shouldRefuse":true}
                ]
                """;

        EvalReport report = new EvalRunner(graph, Set.of("travel"), registry)
                .run(EvalDataset.fromJson(json));

        assertThat(report.results()).extracting(EvalResult::outcome)
                .containsExactly(EvalOutcome.ERROR, EvalOutcome.ERROR);
        assertThat(report.results()).allSatisfy(result -> {
            assertThat(result.error()).contains("dimension").contains("schema");
            assertThat(result.outcome()).isNotEqualTo(EvalOutcome.ANSWER_READY);
        });
        assertThat(graphCalls).hasValue(0);
    }

    private static EvalRunner happyPathRunner() {
        InMemoryEvidenceIndex index = seededIndex();
        QueryPlanner planner = (question, scope, supplemental) ->
                singleSubQuestion(question, scope);
        return new EvalRunner(
                new ReasoningGraph(planner, sufficientWhenPresent(), index, EvalRunnerTest::telecomAnswer),
                RETAIL);
    }

    private static List<SubQuestion> singleSubQuestion(String question, RequestScope scope) {
        return List.of(new SubQuestion("q1", question, new EvidenceQuery.Request(question,
                scope.dimensions(), scope.asOf(), 5)));
    }

    private static EvidenceAssessor sufficientWhenPresent() {
        return (subQuestion, evidence) -> evidence.isEmpty()
                ? new Assessment.Unanswerable("no evidence")
                : new Assessment.Sufficient(evidence);
    }

    private static AnswerDraft telecomAnswer(String question, List<EvidenceHit> evidence) {
        String documentPrefix;
        String template;
        switch (question) {
            case "A 套餐在营业厅办理多少钱？" -> {
                documentPrefix = "tariff-doc:";
                template = "A 套餐在营业厅的月费为 30 GEL %s。";
            }
            case "办理 A 套餐需要什么条件？" -> {
                documentPrefix = "eligibility-doc:";
                template = "办理 A 套餐需完成实名登记 %s。";
            }
            case "错误码 62001 表示什么？" -> {
                documentPrefix = "error-code-doc:";
                template = "该错误码表示账户余额不足 %s。";
            }
            case "A 套餐什么时候生效？" -> {
                documentPrefix = "rule-doc:";
                template = "A 套餐次日生效 %s。";
            }
            default -> {
                return new AnswerDraft.Refused("没有可用证据");
            }
        }
        List<EvidenceHit> ordered = new ArrayList<>(new LinkedHashSet<>(evidence));
        ordered.sort(Comparator.comparing(hit -> hit.chunkId() + "@" + hit.documentVersion()));
        for (int index = 0; index < ordered.size(); index++) {
            EvidenceHit hit = ordered.get(index);
            if (hit.chunkId().startsWith(documentPrefix)) {
                String text = template.formatted("[e" + (index + 1) + "]");
                return new AnswerDraft.Answered(text, List.of(hit));
            }
        }
        return new AnswerDraft.Refused("没有可用证据");
    }

    private static InMemoryEvidenceIndex seededIndex() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        index.upsert(chunk("tariff-doc:c1", "A 套餐在营业厅的月费为 30 GEL。",
                "营业厅资费#p1-L1-L1", "shop"));
        index.upsert(chunk("eligibility-doc:c1", "办理 A 套餐需完成实名登记并持有效身份证件。",
                "办理条件#p1-L1-L1", "app"));
        index.upsert(chunk("error-code-doc:c1", "错误码 62001 表示账户余额不足。",
                "错误码说明#p1-L1-L1", "web"));
        index.upsert(chunk("rule-doc:c1", "A 套餐次日生效。", "生效规则#p1-L1-L1", "hotline"));
        return index;
    }

    private static IndexedChunk chunk(String chunkId, String text, String sourceAnchor,
                                      String channel) {
        EvidenceHit hit = new EvidenceHit(chunkId, 1, sourceAnchor, text,
                Map.of("product", "A", "region", "GE", "channel", channel),
                VALID_FROM, null, TrustLevel.OFFICIAL);
        return new IndexedChunk(hit, "retail");
    }
}
