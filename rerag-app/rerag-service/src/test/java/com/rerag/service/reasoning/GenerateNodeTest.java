package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.reasoning.testsupport.ScriptedAnswerGeneratorTestDouble;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Defensive contract checks and degradation bookkeeping in the generation node. */
class GenerateNodeTest {

    private static final EvidenceHit HIT = ReasoningFixtures.hit("shop", "价格 30 GEL");

    @Test
    void aValidDraftWritesTheDraftAndItsCitations() {
        AnswerGenerator generator = (question, evidence) ->
                new AnswerDraft.Answered("价格 30 GEL [e1]。", List.of(HIT));

        Map<String, Object> update = new GenerateNode(generator).apply(state());

        assertThat(update)
                .containsEntry(ReasoningStateKeys.ANSWER_DRAFT, "价格 30 GEL [e1]。")
                .containsEntry(ReasoningStateKeys.CITATIONS, List.of(HIT));
        assertThat(update).doesNotContainKey(ReasoningStateKeys.GENERATION_UNAVAILABLE);
    }

    @Test
    void anExplicitRefusalWritesItsReason() {
        AnswerGenerator generator = (question, evidence) ->
                new AnswerDraft.Refused("证据不足以回答");

        Map<String, Object> update = new GenerateNode(generator).apply(state());

        assertThat(update)
                .containsEntry(ReasoningStateKeys.GENERATION_REFUSED, true)
                .containsEntry(ReasoningStateKeys.REFUSAL_DETAIL, "证据不足以回答");
    }

    @Test
    void aNullDraftIsDegradedWithoutWritingAnAnswer() {
        assertDegradedWithoutAnswer((question, evidence) -> null);
    }

    @Test
    void aBlankAnswerIsDegradedWithoutWritingAnAnswer() {
        assertDegradedWithoutAnswer((question, evidence) ->
                new AnswerDraft.Answered(" ", List.of(HIT)));
    }

    @Test
    void anAnswerWithoutCitationsIsDegradedWithoutWritingAnAnswer() {
        assertDegradedWithoutAnswer((question, evidence) ->
                new AnswerDraft.Answered("价格 30 GEL", List.of()));
    }

    @Test
    void aBlankRefusalReasonIsDegradedWithoutWritingAnAnswer() {
        assertDegradedWithoutAnswer((question, evidence) ->
                new AnswerDraft.Refused(" "));
    }

    @Test
    void aContractExceptionIsDegradedWithoutWritingAnAnswer() {
        var generator = ScriptedAnswerGeneratorTestDouble.failingWith(
                new LlmResponseException("bad output"));
        assertDegradedWithoutAnswer(generator);
    }

    @Test
    void anOverlongAnswerIsDegradedWithoutWritingAnAnswer() {
        String tooLong = "填".repeat(AnswerGenerator.MAX_ANSWER_LENGTH + 1) + " [e1]";
        assertDegradedWithoutAnswer((question, evidence) ->
                new AnswerDraft.Answered(tooLong, List.of(HIT)));
    }

    @Test
    void anAnswerAtTheLengthLimitIsAccepted() {
        String atLimit = "填".repeat(AnswerGenerator.MAX_ANSWER_LENGTH - 5) + " [e1]";
        Map<String, Object> update = new GenerateNode((question, evidence) ->
                new AnswerDraft.Answered(atLimit, List.of(HIT))).apply(state());

        assertThat(update).containsEntry(ReasoningStateKeys.ANSWER_DRAFT, atLimit);
    }

    @Test
    void theLengthLimitCountsCodePointsForAstralCharacters() {
        String atLimit = "😀".repeat(AnswerGenerator.MAX_ANSWER_LENGTH - 5) + " [e1]";
        assertThat(atLimit.codePointCount(0, atLimit.length()))
                .isEqualTo(AnswerGenerator.MAX_ANSWER_LENGTH);
        Map<String, Object> accepted = new GenerateNode((question, evidence) ->
                new AnswerDraft.Answered(atLimit, List.of(HIT))).apply(state());
        assertThat(accepted).containsEntry(ReasoningStateKeys.ANSWER_DRAFT, atLimit);

        String overLimit = "😀".repeat(AnswerGenerator.MAX_ANSWER_LENGTH - 4) + " [e1]";
        assertDegradedWithoutAnswer((question, evidence) ->
                new AnswerDraft.Answered(overLimit, List.of(HIT)));
    }

    private static void assertDegradedWithoutAnswer(AnswerGenerator generator) {
        Map<String, Object> update = new GenerateNode(generator).apply(state());

        assertThat(update)
                .containsEntry(ReasoningStateKeys.GENERATION_UNAVAILABLE, true)
                .containsEntry(ReasoningStateKeys.DEGRADED, true)
                .containsEntry(ReasoningStateKeys.DEGRADATION_REASON,
                        DegradationReason.GENERATION_CONTRACT_VIOLATION.name())
                .doesNotContainKeys(ReasoningStateKeys.ANSWER, ReasoningStateKeys.ANSWER_DRAFT,
                        ReasoningStateKeys.CITATIONS, ReasoningStateKeys.GENERATION_REFUSED);
    }

    private static OverAllState state() {
        Map<String, Object> values = new HashMap<>();
        values.put(ReasoningStateKeys.QUESTION, "A 套餐在营业厅办理多少钱？");
        values.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of(HIT));
        return new OverAllState(values);
    }
}
