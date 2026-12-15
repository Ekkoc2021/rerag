package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.reasoning.testsupport.ScriptedAnswerGeneratorTestDouble;
import com.rerag.service.reasoning.testsupport.ScriptedEvidenceAssessorTestDouble;
import com.rerag.service.reasoning.testsupport.ScriptedQueryPlannerTestDouble;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Acceptance tests for the online answer slice: reflection finds sufficient evidence, generation
 * produces a draft, deterministic verification accepts or refuses it, and finalisation exposes the
 * verified answer with citations. Refusal paths must never reach generation.
 */
class AnswerGenerationAcceptanceTest {

    private static final AtomicInteger RUN = new AtomicInteger();
    private static final String QUESTION = "A 套餐在营业厅办理多少钱？";

    @Test
    void aSufficientReflectionProducesAVerifiedAnswerWithItsCitations() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "A 套餐在营业厅办理价格为 30 GEL [e1]。", List.of(tariff)));
        var graph = graph(tariff, generator);

        OverAllState state = execute(graph);
        ReasoningResult result = resultOf(state);

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.refusalReason()).isNull();
        assertThat(result.answer()).isEqualTo("A 套餐在营业厅办理价格为 30 GEL [e1]。");
        assertThat(result.citations()).containsExactly(tariff);
        assertThat(state.value(ReasoningStateKeys.ANSWER, String.class))
                .contains(result.answer());
        assertThat(state.value(ReasoningStateKeys.ANSWER_DRAFT, "")).isEmpty();
        assertThat(generator.callCount()).isEqualTo(1);
        assertThat(generator.evidenceOnCall(1)).containsExactly(tariff);
    }

    @Test
    void aNumberMissingFromTheCitedEvidenceRefusesAsVerificationFailed() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "A 套餐在营业厅办理价格为 99 GEL [e1]。", List.of(tariff)));
        var graph = graph(tariff, generator);

        OverAllState state = execute(graph);
        ReasoningResult result = resultOf(state);

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.refusalDetail()).contains("99");
        assertThat(result.answer()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.answerDraft()).isEqualTo("A 套餐在营业厅办理价格为 99 GEL [e1]。");
        assertThat(state.value(ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of())).isEqualTo(List.of());
        assertThat(state.value(ReasoningStateKeys.VERIFICATION_FAILED, false)).isTrue();
    }

    @Test
    void anAnswerWithoutACitationRefusesAsVerificationFailed() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "A 套餐在营业厅办理价格为 30 GEL。", List.of(tariff)));
        var graph = graph(tariff, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.answerDraft()).contains("30 GEL");
    }

    @Test
    void aFabricatedCitationMarkerRefusesAsVerificationFailed() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "A 套餐在营业厅办理价格为 30 GEL [e9]。", List.of(tariff)));
        var graph = graph(tariff, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.answerDraft()).contains("[e9]");
    }

    @Test
    void aGeneratorRefusalMarkerRefusesAsGenerationRefusedWithTheModelReason() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = new ScriptedAnswerGeneratorTestDouble(
                new AnswerDraft.Refused("证据不足以回答该问题"));
        var graph = graph(tariff, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_REFUSED);
        assertThat(result.refusalDetail()).isEqualTo("证据不足以回答该问题");
        assertThat(result.answer()).isNull();
        assertThat(result.answerDraft()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void aGeneratorContractViolationRefusesAsGenerationUnavailableWithoutFallingBack() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = ScriptedAnswerGeneratorTestDouble.failingWith(
                new LlmResponseException("fabricated citation e9"));
        var graph = graph(tariff, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_UNAVAILABLE);
        assertThat(result.answer()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.GENERATION_CONTRACT_VIOLATION.name());
    }

    @Test
    void aModelInvocationFailureDuringGenerationPropagates() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var generator = ScriptedAnswerGeneratorTestDouble.failingWith(
                new ModelInvocationException("gateway down", new IllegalStateException("down")));
        var graph = graph(tariff, generator);

        assertThatThrownBy(() -> graph.run(
                ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL)))
                .isInstanceOf(ModelInvocationException.class);
    }

    @Test
    void refusalPathsNeverInvokeTheGenerator() {
        EvidenceHit tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var planner = new ScriptedQueryPlannerTestDouble(List.of(
                ReasoningFixtures.subQuestion("sq-1", QUESTION,
                        ReasoningFixtures.criteria(QUESTION, ReasoningFixtures.SHOP))));
        var assessor = new ScriptedEvidenceAssessorTestDouble(
                new Assessment.Unanswerable("no evidence"));
        EvidenceRetriever empty = query -> List.of();
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "never used", List.of(tariff)));
        var graph = new ReasoningGraph(planner, assessor, empty, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(generator.callCount()).isZero();
    }

    @Test
    void aConflictRefusesBeforeGenerationIsCalled() {
        var first = ReasoningFixtures.tariff("shop-a", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        var second = ReasoningFixtures.tariff("shop-b", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "40 GEL");
        var criteria = ReasoningFixtures.criteria(QUESTION, ReasoningFixtures.SHOP);
        var planner = new ScriptedQueryPlannerTestDouble(List.of(
                ReasoningFixtures.subQuestion("sq-1", QUESTION, criteria)));
        var assessor = new ScriptedEvidenceAssessorTestDouble(
                new Assessment.Sufficient(List.of(first.hit())));
        EvidenceRetriever retriever = query -> List.of(first.hit(), second.hit());
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "营业厅价格为 30 GEL [e1]。", List.of(first.hit())));
        var graph = new ReasoningGraph(planner, assessor, retriever, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.CONFLICT);
        assertThat(result.citations()).isEmpty();
        assertThat(generator.callCount()).isZero();
    }

    @Test
    void inapplicableEvidenceRefusesBeforeGenerationIsCalled() {
        var webTariff = ReasoningFixtures.tariff("web-shop", ReasoningFixtures.WEB,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "20 GEL");
        var criteria = ReasoningFixtures.criteria(QUESTION, ReasoningFixtures.SHOP);
        var planner = new ScriptedQueryPlannerTestDouble(List.of(
                ReasoningFixtures.subQuestion("sq-1", QUESTION, criteria)));
        var assessor = new ScriptedEvidenceAssessorTestDouble(
                new Assessment.Sufficient(List.of(webTariff.hit())));
        EvidenceRetriever retriever = query -> List.of(webTariff.hit());
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "营业厅价格为 20 GEL [e1]。", List.of(webTariff.hit())));
        var graph = new ReasoningGraph(planner, assessor, retriever, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(generator.callCount()).isZero();
    }

    @Test
    void reflectionUnavailableRefusesBeforeGenerationIsCalled() {
        var tariff = ReasoningFixtures.hit("current-shop", "营业厅 A 套餐 30 GEL");
        var criteria = ReasoningFixtures.criteria(QUESTION, ReasoningFixtures.SHOP);
        var planner = new ScriptedQueryPlannerTestDouble(List.of(
                ReasoningFixtures.subQuestion("sq-1", QUESTION, criteria)));
        EvidenceAssessor unavailableAssessor = (subQuestion, evidence) -> {
            throw new LlmResponseException("assessor contract violation");
        };
        EvidenceRetriever retriever = query -> List.of(tariff);
        var generator = new ScriptedAnswerGeneratorTestDouble(new AnswerDraft.Answered(
                "营业厅价格为 30 GEL [e1]。", List.of(tariff)));
        var graph = new ReasoningGraph(planner, unavailableAssessor, retriever, generator);

        ReasoningResult result = resultOf(execute(graph));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.REFLECTION_UNAVAILABLE);
        assertThat(generator.callCount()).isZero();
    }

    private static ReasoningGraph graph(EvidenceHit hit, AnswerGenerator generator) {
        var criteria = ReasoningFixtures.criteria(QUESTION, ReasoningFixtures.SHOP);
        var planner = new ScriptedQueryPlannerTestDouble(List.of(
                ReasoningFixtures.subQuestion("sq-1", QUESTION, criteria)));
        var assessor = new ScriptedEvidenceAssessorTestDouble(
                new Assessment.Sufficient(List.of(hit)));
        EvidenceRetriever retriever = query -> List.of(hit);
        return new ReasoningGraph(planner, assessor, retriever, generator);
    }

    private static OverAllState execute(ReasoningGraph graph) {
        return graph.compiled()
                .invoke(ReasoningGraph.initialState(
                                ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL)),
                        RunnableConfig.builder().threadId("answer-" + RUN.incrementAndGet()).build())
                .orElseThrow(() -> new AssertionError("Reasoning graph returned no state"));
    }

    private static ReasoningResult resultOf(OverAllState state) {
        return state.value(ReasoningStateKeys.RESULT, ReasoningResult.class)
                .orElseThrow(() -> new AssertionError("Reasoning result is missing"));
    }
}
