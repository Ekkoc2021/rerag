package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnswerResponseMapperTest {

    private static final Instant FROM = Instant.parse("2026-05-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");

    private final AnswerResponseMapper mapper = new AnswerResponseMapper();

    @Test
    void rewritesOnlyTheCitedSecondEvidenceToPublicCitationNumberOne() {
        EvidenceHit first = hit("a", "20 GEL");
        EvidenceHit second = hit("b", "30 GEL");
        ReasoningResult result = answerReady(List.of(second),
                List.of(new Assessment.Sufficient(List.of(first, second))),
                "价格是 30 GEL [e2]。");

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.answer()).isEqualTo("价格是 30 GEL [1]。");
        assertThat(response.citations()).containsExactly(
                new AnswerResponse.Citation("b", 1, "anchor/b", "30 GEL"));
        assertThat(response.originalAnswer()).isEqualTo("价格是 30 GEL [e2]。");
        assertThat(response.cached()).isFalse();
    }

    @Test
    void mapsACachedAnswerWithTheCacheFlagAndWithoutReasoningMetadata() {
        CachedAnswer cached = new CachedAnswer("价格是 30 GEL [1]。",
                List.of(new CachedAnswer.Citation("b", 1, "anchor/b", "30 GEL")),
                Instant.parse("2026-06-01T00:00:00Z"));

        AnswerResponse response = mapper.toCachedResponse(cached, "trace-1");

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(response.answer()).isEqualTo("价格是 30 GEL [1]。");
        assertThat(response.citations()).containsExactly(
                new AnswerResponse.Citation("b", 1, "anchor/b", "30 GEL"));
        assertThat(response.cached()).isTrue();
        assertThat(response.degraded()).isFalse();
        assertThat(response.rounds()).isZero();
        assertThat(response.refusalReason()).isNull();
        assertThat(response.refusalDetail()).isNull();
    }

    @Test
    void rewritesMarkersInTheReturnedCitationOrder() {
        EvidenceHit first = hit("a", "20 GEL");
        EvidenceHit second = hit("b", "30 GEL");
        ReasoningResult result = answerReady(List.of(second, first),
                List.of(new Assessment.Sufficient(List.of(second, first))),
                "B 是 30 GEL [e2]，A 是 20 GEL [e1]。");

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.answer()).isEqualTo("B 是 30 GEL [1]，A 是 20 GEL [2]。");
        assertThat(response.citations()).extracting(AnswerResponse.Citation::chunkId)
                .containsExactly("b", "a");
    }

    @Test
    void leavesAnAnswerWithoutMarkersUnchanged() {
        EvidenceHit first = hit("a", "20 GEL");
        EvidenceHit second = hit("b", "30 GEL");
        ReasoningResult result = answerReady(List.of(second),
                List.of(new Assessment.Sufficient(List.of(first, second))),
                "没有引用标记的答案。");

        assertThat(mapper.toResponse(result, "trace-1").answer()).isEqualTo("没有引用标记的答案。");
    }

    @Test
    void normalizesFullWidthMarkersBeforeNumbering() {
        EvidenceHit first = hit("a", "20 GEL");
        EvidenceHit second = hit("b", "30 GEL");
        ReasoningResult result = answerReady(List.of(second),
                List.of(new Assessment.Sufficient(List.of(first, second))),
                "价格是 30 GEL ［ｅ２］。");

        assertThat(mapper.toResponse(result, "trace-1").answer()).isEqualTo("价格是 30 GEL [1]。");
    }

    @Test
    void returnsTheSameTruncatedEvidenceTextViewUsedForGenerationAndVerification() {
        String longText = "x".repeat(PromptText.MAX_EVIDENCE_TEXT_LENGTH + 100);
        EvidenceHit longHit = hit("long", longText);
        ReasoningResult result = answerReady(List.of(longHit),
                List.of(new Assessment.Sufficient(List.of(longHit))), "价格 [e1]。");

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.citations()).singleElement().satisfies(citation -> {
            assertThat(citation.text()).isEqualTo(PromptText.evidenceText(longText));
            assertThat(citation.text().length()).isLessThan(longText.length());
        });
    }

    @Test
    void hidesAVerificationViolationBehindAStableCode() {
        String internalDetail = "number 99 GEL does not appear in the cited evidence";
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.VERIFICATION_FAILED, internalDetail, 1, List.of(), List.of(),
                List.of(), null, "99 GEL [e1]", false, null);

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.refusalDetail()).isEqualTo("verification_failed");
        assertThat(response.originalRefusalDetail()).isEqualTo(internalDetail);
        assertThat(response.answer()).isNull();
        assertThat(response.citations()).isEmpty();
    }

    @Test
    void normalizesAndLimitsTheGenerationRefusalReason() {
        String reason = "证据不足\n请转人工处理\n" + "x".repeat(300);
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.REFUSED,
                RefusalReason.GENERATION_REFUSED, reason, 1, List.of(), List.of(), List.of(),
                null, null, false, null);

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.refusalDetail())
                .doesNotContain("\n", "\r")
                .startsWith("证据不足 请转人工处理");
        assertThat(response.refusalDetail().length()).isLessThanOrEqualTo(201);
        assertThat(response.originalRefusalDetail()).isEqualTo(reason);
    }

    @Test
    void exposesOnlyTheStableBackupCode() {
        var only = hit("a", "30 GEL");
        var result = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,
                List.of(),List.of(new Assessment.Sufficient(List.of(only))),List.of(only),
                "价格 [e1]。",null,true,"MODEL_FALLBACK+private diagnostic");
        assertThat(mapper.toResponse(result,"trace-1").degradationReason()).isEqualTo("model_fallback");
    }

    @Test
    void mapsTheDegradationReasonToAStablePublicCode() {
        EvidenceHit only = hit("a", "30 GEL");
        ReasoningResult result = new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1,
                List.of(), List.of(new Assessment.Sufficient(List.of(only))), List.of(only),
                "价格 [e1]。", null, true, "PLANNER_CONTRACT_VIOLATION");

        AnswerResponse response = mapper.toResponse(result, "trace-1");

        assertThat(response.degraded()).isTrue();
        assertThat(response.degradationReason()).isEqualTo("planner_contract_violation");
    }

    private static ReasoningResult answerReady(List<EvidenceHit> citations,
                                               List<Assessment> assessments, String answer) {
        return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                assessments, citations, answer, null, false, null);
    }

    private static EvidenceHit hit(String chunkId, String text) {
        return new EvidenceHit(chunkId, 1, "anchor/" + chunkId, text,
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                FROM, UNTIL, TrustLevel.OFFICIAL);
    }
}
