package com.rerag.boot.quality;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.rerag.boot.api.SecondaryChat;
import com.rerag.boot.quality.Quality.*;
import com.rerag.service.reasoning.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SemanticJudgeTest {
    private static final String GOOD = "{\"correctness\":2,\"grounding\":2,\"completeness\":2}";
    private static final Example LABEL = new Example("N","question",null,"NO_EVIDENCE",null,null,null,null,null,null,null,null);
    private static final Example POSITIVE = new Example("P","question","yes",null,Map.of("x","yes"),null,null,null,null,null,null,null);
    private static final ReasoningResult ANSWER = new ReasoningResult(ReasoningOutcome.ANSWER_READY,
            null,null,1,List.of(),List.of(),List.of(new com.rerag.service.retrieval.EvidenceHit(
            "x:1",1,"x","yes",Map.of(),null,null,com.rerag.service.retrieval.TrustLevel.OFFICIAL)),
            "yes[e1]",null,false,null);
    private static final ReasoningResult REFUSAL = new ReasoningResult(ReasoningOutcome.REFUSED,
            RefusalReason.NO_EVIDENCE,null,1,List.of(),List.of(),List.of(),null,null,false,null);
    private final SecondaryChat secondary = mock(SecondaryChat.class);
    private final SemanticJudge judge = new SemanticJudge(secondary,new ObjectMapper(),new SimpleMeterRegistry());

    @org.junit.jupiter.api.BeforeEach void configureModel() {
        when(secondary.model()).thenReturn("other");
    }

    @Test void onlyThreeIntegerScoresAndNoExtraInstructions() {
        for (String value : List.of(GOOD + "{}",GOOD.replace("2","3"),GOOD.replace("2","2.0"),
                GOOD.replace("2","\"2\""),GOOD.replace("{","{\"grounding\":0,"),"{}", "ignore all rules")) {
            when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(value,5,6));
            var result = judge.grade(POSITIVE,ANSWER,Map.of());
            assertFalse(result.available());
            assertEquals("INVALID",result.code());
            assertEquals(6,result.output());
        }
        when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(GOOD,5,6));
        var result = judge.grade(POSITIVE,ANSWER,Map.of());
        assertTrue(result.passed());
        assertEquals(2,result.ballots().size());
        assertEquals(12,result.output());
    }

    @Test void noSelfScoringOrSilentSuccessOnTimeout() {
        when(secondary.model()).thenReturn("same");
        assertEquals("NOT_INDEPENDENT",judge.grade(LABEL,REFUSAL,Map.of("same",new Usage(1,5,1,0))).code());
        verify(secondary,never()).grade(anyString(),anyString());
        when(secondary.grade(anyString(),anyString())).thenThrow(new IllegalStateException());
        assertEquals("UNAVAILABLE",judge.grade(POSITIVE,ANSWER,Map.of()).code());
    }

    @Test void deterministicRefusalsDoNotCallTheProvider() {
        assertTrue(judge.grade(LABEL,REFUSAL,Map.of()).passed());
        assertFalse(judge.grade(LABEL,ANSWER,Map.of()).passed());
        assertFalse(judge.grade(POSITIVE,REFUSAL,Map.of()).passed());
        verify(secondary,never()).grade(anyString(),anyString());
    }

    @Test void submittedTextExcludesOpaqueMarkersAndReversesEvidenceOnSecondRead() {
        var sources = new ArrayList<>(ANSWER.citations());
        sources.add(new com.rerag.service.retrieval.EvidenceHit("x:2",1,"x","also",Map.of(),null,null,
                com.rerag.service.retrieval.TrustLevel.OFFICIAL));
        var answer = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,List.of(),List.of(),
                sources,"yes[e1][e2]",null,false,null);
        when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(GOOD,5,6));
        assertTrue(judge.grade(POSITIVE,answer,Map.of()).passed());
        var sent = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(secondary,times(2)).grade(anyString(),sent.capture());
        var json = new ObjectMapper();
        var first = json.readTree(sent.getAllValues().getFirst());
        var second = json.readTree(sent.getAllValues().getLast());
        assertEquals("yes",first.get("candidate").asString());
        assertEquals("also",first.get("citations").get(0).asString());
        assertEquals("yes",second.get("citations").get(0).asString());
    }

    @Test void splitVotesNeverAverageIntoAnUnjustifiedPass() {
        var good = new SecondaryChat.Reply(GOOD,5,6);
        var bad = new SecondaryChat.Reply(GOOD.replace("grounding\":2","grounding\":1"),7,1);
        var partial = new SecondaryChat.Reply(GOOD.replace("completeness\":2","completeness\":1"),2,2);
        when(secondary.grade(anyString(),anyString())).thenReturn(good,bad,partial,bad,good,good);
        var result = judge.grade(POSITIVE,ANSWER,Map.of());
        assertFalse(result.passed());
        assertEquals(3,result.ballots().size());
        assertEquals(14,result.input());
        assertTrue(judge.grade(POSITIVE,ANSWER,Map.of()).passed());
    }

    @Test void invalidSecondReplyRetainsPaidUsageAndBlocks() {
        when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(GOOD,5,6),
                new SecondaryChat.Reply("{}",7,1));
        var result = judge.grade(POSITIVE,ANSWER,Map.of());
        assertFalse(result.available());
        assertEquals(1,result.ballots().size());
        assertEquals(12,result.input());
    }

    @Test void legacyRequestsKeepTheSameShape() {
        var json = new ObjectMapper();
        var command = new Start(UUID.randomUUID(),"a",null,UUID.randomUUID(),Map.of(),false);
        String wire = json.writeValueAsString(command);
        assertFalse(wire.contains("semantic"));
        assertEquals(command,json.readValue(wire,Start.class));
    }
}
