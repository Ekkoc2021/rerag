package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.reasoning.testsupport.MissOnceThenDelegateEvidenceRetrieverTestDouble;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

/**
 * End-to-end acceptance for the real LLM adapters inside the real graph. The ChatModel is mocked,
 * so no network is used, but planning, retrieval, assessment, scope enforcement and finalisation all
 * run through production code.
 */
class LlmReasoningAcceptanceTest {

    private static final String QUESTION = "A 套餐在营业厅办理多少钱？";

    @Test
    void realAdaptersDriveTheGraphToAnAnswerReadyResult() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);

        StubChatModel model = new StubChatModel(
                planJson(),
                gapJson(),
                planJson(),
                sufficientJson("e1"));
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                new MissOnceThenDelegateEvidenceRetrieverTestDouble(index));

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.refusalReason()).isNull();
        assertThat(result.rounds()).isEqualTo(2);
        assertThat(result.evidence()).containsExactly(currentShop.hit());
        assertThat(model.prompts()).hasSize(4);
    }

    @Test
    void realAdaptersRefuseWhenTheAssessorFindsNoAnswer() {
        StubChatModel model = new StubChatModel(
                planJson(),
                """
                        {"verdict":"UNANSWERABLE","reason":"知识库中没有该套餐的营业厅资费"}
                        """);
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                query -> java.util.List.of());

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.rounds()).isEqualTo(1);
        assertThat(result.evidence()).isEmpty();
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void aPlannerFormatErrorDegradesToTheOriginalQuestionAndStillAnswers() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel("这不是规划 JSON", sufficientJson("e1"));
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                index);

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.refusalReason()).isNull();
        assertThat(result.rounds()).isEqualTo(1);
        assertThat(result.evidence()).containsExactly(currentShop.hit());
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.PLANNER_CONTRACT_VIOLATION.name());
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void anAssessorFormatErrorRefusesAsReflectionUnavailableInsteadOfNoEvidence() {
        StubChatModel model = new StubChatModel(planJson(), "这不是评估 JSON");
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                query -> java.util.List.of());

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.REFLECTION_UNAVAILABLE);
        assertThat(result.refusalReason()).isNotEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
        assertThat(result.evidence()).isEmpty();
        assertThat(result.assessments()).isEmpty();
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void aTransportFailurePropagatesInsteadOfBeingDegraded() {
        ChatClient chatClient = ChatClient.builder(
                StubChatModel.failingWith(new IllegalStateException("gateway down"))).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                query -> java.util.List.of());

        assertThatThrownBy(() -> graph.run(
                ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL)))
                .isInstanceOf(ModelInvocationException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .satisfies(failure -> assertThat(((ReragException) failure).getCode())
                        .isEqualTo(ModelInvocationException.ERROR_CODE));
    }

    @Test
    void anAssessorFormatErrorOnARetryRoundAlsoRefusesAsReflectionUnavailable() {
        StubChatModel model = new StubChatModel(
                planJson(),
                gapJson(),
                planJson(),
                "这不是第二轮的评估 JSON");
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                query -> java.util.List.of());

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.REFLECTION_UNAVAILABLE);
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
        assertThat(result.rounds()).isEqualTo(2);
        assertThat(result.assessments()).isEmpty();
        assertThat(model.prompts()).hasSize(4);
    }

    @Test
    void conflictingMetadataForTheSameEvidenceIdFailsHardInsteadOfBecomingReflectionUnavailable() {
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        var original = currentShop.hit();
        var altered = new EvidenceHit(original.chunkId(), original.documentVersion(),
                original.sourceAnchor(), "999 GEL", original.productCode(), original.region(),
                original.channel(), original.validFrom(), original.validUntil(), original.trust());

        StubChatModel model = new StubChatModel(planJson());
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                query -> java.util.List.of(original, altered));

        assertThatThrownBy(() -> graph.run(
                ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(LlmResponseException.class)
                .hasMessageContaining(original.chunkId() + "@" + original.documentVersion());
    }

    private static String planJson() {
        return """
                {"subQuestions":[{"id":"sq-1","text":"营业厅当前价格",
                "searchQuestion":"A 套餐 营业厅 当前生效资费","productCode":"A"}]}
                """;
    }

    private static String gapJson() {
        return """
                {"verdict":"GAP","newCriteria":{
                  "searchQuestion":"补充检索 A 套餐 营业厅 当前生效资费","productCode":"A"}}
                """;
    }

    private static String sufficientJson(String evidenceRef) {
        return "{\"verdict\":\"SUFFICIENT\",\"evidenceIds\":[\"" + evidenceRef + "\"]}";
    }
}
