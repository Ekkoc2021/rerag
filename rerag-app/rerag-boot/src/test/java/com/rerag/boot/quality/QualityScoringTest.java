package com.rerag.boot.quality;

import static org.junit.jupiter.api.Assertions.*;

import com.rerag.boot.quality.Quality.*;
import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class QualityScoringTest {
    @Test void approvedAlternativesRespectVersionAndNeverReplaceOtherRequiredDocuments() {
        var label = new Example("P","price?","30 GEL",null,Map.of("price","monthly fee","policy","terms"),
                null,null,null,null,null,null,Map.of("price",List.of("30 GEL")));
        QualityController.validateLabel(label);
        for (long version : List.of(1L,2L)) {
            var result = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,List.of(),List.of(),
                    List.of(hit(version)),"30 GEL[e1]",null,false,null);
            Result row = QualityScoring.evaluate(label,"a",result,List.of(hit(version)),Map.of(),5,List.of());
            assertEquals(version == 1 ? "EQUIVALENT" : null,row.citations().getFirst().matchKind());
            assertEquals(version == 1 ? 1 : 0,row.firstRank());
            assertTrue(row.missing().contains("policy"));
            assertFalse(row.passed());
        }
        var bad = new Example("P","price?","30 GEL",null,Map.of("price","monthly fee"),
                null,null,null,null,null,null,Map.of("wrong",List.of("30 GEL")));
        assertThrows(ResponseStatusException.class,() -> QualityController.validateLabel(bad));
    }
    @Test void semanticGatesNeedCompleteReceiptsAndIndependentJointPasses() {
        var positive = answer("a","30 GEL",1);
        var negative = refusal("a",RefusalReason.NO_EVIDENCE);
        var ok = new Judgment("v1","judge",2,2,2,"OK",true,501,7,3,List.of());
        var bad = new Judgment("v1","judge",2,1,2,"UNSUPPORTED",false,500,5,4,List.of());
        var summary = QualityScoring.summarize(SUITE,"a",null,
                List.of(positive.withJudgment(bad),negative.withJudgment(ok)),Map.of(),true);
        assertEquals(2,summary.candidate().passed());
        assertEquals(1,summary.candidate().semantic().joint());
        assertEquals(19,summary.candidate().semantic().tokens());
        assertEquals(400,summary.candidate().p95());
        assertFalse(QualityGate.passed(run(summary,Status.COMPLETE,false,0)));
        var missing = QualityScoring.summarize(SUITE,"a",null,List.of(positive,negative),Map.of(),true);
        assertEquals(2,missing.candidate().semantic().unavailable());
        assertTrue(missing.blockers().contains("语义裁判回执不完整"));
    }
    private static final Example PRICE = new Example("P","price?","30 GEL",null,Map.of("price","30 GEL"),
            null,List.of("30 GEL"),Set.of("retail"),null,null,null,null);
    private static final Example REFUSAL = new Example("N","secret?",null,"NO_EVIDENCE",null,null,
            null,Set.of("retail"),null,null,null,null);
    private static final Map<String,Usage> USAGE = Map.of("flash",new Usage(2,100,30,0));
    private static final Rules RULES = new Rules(100,100,1000,0,500);
    private static final Suite SUITE = new Suite(new Dataset(UUID.randomUUID(),"set",1,"prices","admin",
            Instant.EPOCH,2,Set.of("retail"),RULES),List.of(PRICE,REFUSAL));

    private static EvidenceHit hit(long version) {
        return new EvidenceHit("price:part",version,"a","30 GEL",Map.of(),null,null,TrustLevel.OFFICIAL);
    }

    private static Result answer(String ref, String text, long version) {
        var outcome = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,List.of(),List.of(),
                List.of(hit(version)),text,null,false,null);
        return QualityScoring.evaluate(PRICE,ref,outcome,List.of(hit(2),hit(1)),USAGE,400,List.of());
    }

    private static Result refusal(String ref, RefusalReason reason) {
        var outcome = new ReasoningResult(ReasoningOutcome.REFUSED,reason,null,1,List.of(),List.of(),
                List.of(),null,null,false,null);
        return QualityScoring.evaluate(REFUSAL,ref,outcome,List.of(),USAGE,200,List.of());
    }

    @Test void versionAndNumericBoundariesMatter() {
        assertTrue(answer("a","30 gel[e1]",1).passed());
        assertFalse(answer("a","130 GEL",1).passed());
        assertFalse(answer("a","30 GEL",2).passed());
        assertEquals(2,answer("a","30 GEL",1).firstRank());
        assertEquals(List.of("price"),answer("a","30 GEL",2).missing());
    }

    @Test void longerPricesAreNotEquivalentEvidence() {
        var expensive = new EvidenceHit("price:2",1,"b","130 GEL",Map.of(),null,null,TrustLevel.OFFICIAL);
        var answer = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,List.of(),List.of(),
                List.of(expensive),"30 GEL[e1]",null,false,null);
        var label = new Example("A","price?","30 GEL",null,Map.of("price","monthly fee"),null,null,
                null,null,null,null,Map.of("price",List.of("30 GEL")));
        for (Example example : List.of(PRICE, label)) {
            var row = QualityScoring.evaluate(example,"a",answer,List.of(expensive),Map.of(),5,List.of());
            assertEquals(0,row.firstRank());
            assertNull(row.citations().getFirst().matchKind());
            assertFalse(row.passed());
        }
    }

    @Test void pairedByIdAndNotByOrder() {
        var summary = QualityScoring.summarize(SUITE,"new","old",List.of(
                refusal("old",RefusalReason.CONFLICT),answer("new","130 GEL",1),
                answer("old","30 GEL",1),refusal("new",RefusalReason.NO_EVIDENCE)),Map.of());
        assertEquals(List.of("P"),summary.regressions());
        assertEquals(List.of("N"),summary.gains());
        assertEquals(1,summary.candidate().refused());
        assertEquals(0.5,summary.candidate().mrr());
        assertEquals(1,summary.candidate().recall());
        assertEquals(400,summary.candidate().p95());
        assertEquals(260,summary.candidate().tokens());
        assertNull(summary.candidate().cost());
        assertTrue(summary.blockers().contains("退步题数超限"));
    }

    @Test void incompleteReportsCannotPassAndServiceErrorsNeverCountAsRefusals() {
        var good = answer("a","30 GEL",1);
        assertThrows(IllegalStateException.class,
                () -> QualityScoring.summarize(SUITE,"a",null,List.of(good),Map.of()));
        var error = QualityScoring.error(REFUSAL,"a",1900,Map.of(),"PIPELINE_FAILURE");
        var summary = QualityScoring.summarize(SUITE,"a",null,List.of(error,good),Map.of());
        assertEquals(1,summary.candidate().errors());
        assertEquals(0,summary.candidate().refused());
        assertTrue(summary.blockers().containsAll(List.of("拒答原因未全部匹配","P95 延迟超限")));
    }

    @Test void costRequiresReceiptsAndPricesForEveryModel() {
        var prices = Map.of("flash",new Rate(BigDecimal.ONE,BigDecimal.TEN));
        assertEquals(0,QualityScoring.cost(USAGE,prices).compareTo(new BigDecimal("0.0004")));
        var meter = new QualityWorker.Meter();
        meter.invoked("flash",100,null);
        meter.invoked("flash",20,5);
        assertEquals(1,meter.snapshot().get("flash").unknown());
        assertNull(QualityScoring.cost(meter.snapshot(),prices));
        assertNull(QualityScoring.cost(USAGE,Map.of()));
    }

    @Test void noExpectedFailureOrMissingEvidenceAsGold() {
        QualityController.validateLabel(PRICE);
        QualityController.validateLabel(REFUSAL);
        for (String invalid : List.of("GENERATION_UNAVAILABLE","VERIFICATION_FAILED","")) {
            var label = new Example("X","?",null,invalid,null,null,null,null,null,null,null,null);
            assertThrows(ResponseStatusException.class,() -> QualityController.validateLabel(label));
        }
    }

    @Test void gateRejectsStaleIncompleteOrDisputedResults() {
        var summary = QualityScoring.summarize(SUITE,"a",null,List.of(
                answer("a","30 GEL",1),refusal("a",RefusalReason.NO_EVIDENCE)),Map.of());
        assertTrue(summary.blockers().isEmpty());
        assertTrue(QualityGate.passed(run(summary,Status.COMPLETE,false,0)));
        assertFalse(QualityGate.passed(run(summary,Status.RUNNING,false,0)));
        assertFalse(QualityGate.passed(run(summary,Status.COMPLETE,true,0)));
        assertFalse(QualityGate.passed(run(summary,Status.COMPLETE,false,1)));
    }

    private static Run run(Summary summary, Status status, boolean stale, int issues) {
        return new Run(UUID.randomUUID(),SUITE.dataset().id(),"a",null,"admin",Instant.now(),1,"v1",status,
                2,2,null,summary,stale,issues);
    }

    @Test void spaceAndHistoryAreRequiredForReports() {
        assertFalse(new QualityAccess.Scope(Set.of("course"),Instant.MIN).sees(SUITE.dataset()));
        assertFalse(new QualityAccess.Scope(Set.of("retail"),Instant.now()).sees(SUITE.dataset()));
        assertTrue(new QualityAccess.Scope(Set.of("retail"),Instant.MIN).sees(SUITE.dataset()));
    }

    @Test void labelsAndSnapshotsRoundTrip() {
        var json = new ObjectMapper();
        assertEquals(SUITE,json.readValue(json.writeValueAsString(SUITE),Suite.class));
    }
}
