package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import com.rerag.service.reasoning.testsupport.MissOnceThenDelegateEvidenceRetrieverTestDouble;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

/**
 * End-to-end acceptance for the real LLM adapters inside the real graph. The ChatModel is mocked,
 * so no network is used, but planning, retrieval, assessment, generation, verification, scope
 * enforcement and finalisation all run through production code.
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
                sufficientJson("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = graph(chatClient,
                new MissOnceThenDelegateEvidenceRetrieverTestDouble(index));

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.refusalReason()).isNull();
        assertThat(result.rounds()).isEqualTo(2);
        assertThat(result.answer()).isEqualTo("营业厅办理 A 套餐需要 30 GEL [e1]。");
        assertThat(result.citations()).containsExactly(currentShop.hit());
        assertThat(model.prompts()).hasSize(5);
    }

    @Test
    void realAdaptersGenerateAndVerifyAnAnswerInOneRound() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel(
                planJson(),
                sufficientJson("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));

        ReasoningResult result = graph(ChatClient.builder(model.model()).build(), index)
                .run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.rounds()).isEqualTo(1);
        assertThat(result.answer()).contains("30 GEL");
        assertThat(result.citations()).containsExactly(currentShop.hit());
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void aNumberNotGroundedInTheCitedEvidenceRefusesAsVerificationFailed() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel(
                planJson(),
                sufficientJson("e1"),
                answerJson("营业厅办理 A 套餐需要 99 GEL [e1]。", "e1"));

        ReasoningResult result = graph(ChatClient.builder(model.model()).build(), index)
                .run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.refusalDetail()).contains("99");
        assertThat(result.answer()).isNull();
        assertThat(result.answerDraft()).contains("99 GEL");
        assertThat(result.citations()).isEmpty();
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void aMalformedGenerationOutputRefusesAsGenerationUnavailable() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel(
                planJson(),
                sufficientJson("e1"),
                "这不是答案 JSON");

        ReasoningResult result = graph(ChatClient.builder(model.model()).build(), index)
                .run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_UNAVAILABLE);
        assertThat(result.answer()).isNull();
        assertThat(result.answerDraft()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.GENERATION_CONTRACT_VIOLATION.name());
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void aGeneratorRefusalMarkerRefusesAsGenerationRefusedWithTheModelReason() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel(
                planJson(),
                sufficientJson("e1"),
                """
                        {"refused":true,"reason":"证据不足以回答该问题"}
                        """);

        ReasoningResult result = graph(ChatClient.builder(model.model()).build(), index)
                .run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_REFUSED);
        assertThat(result.refusalDetail()).isEqualTo("证据不足以回答该问题");
        assertThat(result.answer()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.degraded()).isFalse();
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void aFabricatedEvidenceReferenceFromTheGeneratorRefusesAsGenerationUnavailable() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel(
                planJson(),
                sufficientJson("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e9]。", "e9"));

        ReasoningResult result = graph(ChatClient.builder(model.model()).build(), index)
                .run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.GENERATION_UNAVAILABLE);
        assertThat(result.answer()).isNull();
        assertThat(result.answerDraft()).isNull();
        assertThat(result.citations()).isEmpty();
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.GENERATION_CONTRACT_VIOLATION.name());
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void realAdaptersRefuseWhenTheAssessorFindsNoAnswer() {
        StubChatModel model = new StubChatModel(
                planJson(),
                """
                        {"verdict":"UNANSWERABLE","reason":"知识库中没有该套餐的营业厅资费"}
                        """);
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = graph(chatClient, query -> java.util.List.of());

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.rounds()).isEqualTo(1);
        assertThat(result.citations()).isEmpty();
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void aPlannerFormatErrorDegradesToTheOriginalQuestionAndStillAnswers() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);
        StubChatModel model = new StubChatModel("这不是规划 JSON", sufficientJson("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"));
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = graph(chatClient, index);

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(result.refusalReason()).isNull();
        assertThat(result.rounds()).isEqualTo(1);
        assertThat(result.answer()).contains("30 GEL");
        assertThat(result.citations()).containsExactly(currentShop.hit());
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.PLANNER_CONTRACT_VIOLATION.name());
        assertThat(model.prompts()).hasSize(3);
    }

    @Test
    void anAssessorFormatErrorRefusesAsReflectionUnavailableInsteadOfNoEvidence() {
        StubChatModel model = new StubChatModel(planJson(), "这不是评估 JSON");
        ChatClient chatClient = ChatClient.builder(model.model()).build();
        ReasoningGraph graph = graph(chatClient, query -> java.util.List.of());

        ReasoningResult result = graph.run(ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL));

        assertThat(result.outcome()).isEqualTo(ReasoningOutcome.REFUSED);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.REFLECTION_UNAVAILABLE);
        assertThat(result.refusalReason()).isNotEqualTo(RefusalReason.NO_EVIDENCE);
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReason())
                .isEqualTo(DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
        assertThat(result.citations()).isEmpty();
        assertThat(result.assessments()).isEmpty();
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void aTransportFailurePropagatesInsteadOfBeingDegraded() {
        ChatClient chatClient = ChatClient.builder(
                StubChatModel.failingWith(new IllegalStateException("gateway down"))).build();
        ReasoningGraph graph = graph(chatClient, query -> java.util.List.of());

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
        ReasoningGraph graph = graph(chatClient, query -> java.util.List.of());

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
        ReasoningGraph graph = graph(chatClient, query -> java.util.List.of(original, altered));

        assertThatThrownBy(() -> graph.run(
                ReasoningFixtures.request(QUESTION, ReasoningFixtures.RETAIL)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(LlmResponseException.class)
                .hasMessageContaining(original.chunkId() + "@" + original.documentVersion());
    }

    private static ReasoningGraph graph(ChatClient chatClient, EvidenceRetriever retriever) {
        return new ReasoningGraph(
                new LlmQueryPlanner(chatClient),
                new LlmEvidenceAssessor(chatClient),
                retriever,
                new LlmAnswerGenerator(chatClient));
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

    private static String answerJson(String answer, String evidenceRef) {
        return "{\"answer\":\"" + answer + "\",\"evidenceIds\":[\"" + evidenceRef + "\"]}";
    }
}
