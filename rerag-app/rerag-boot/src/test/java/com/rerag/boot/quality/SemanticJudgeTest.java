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
    private static final Example LABEL = new Example("N","question",null,"NO_EVIDENCE",null,null,null,null,null,null,null);
    private static final ReasoningResult REFUSAL = new ReasoningResult(ReasoningOutcome.REFUSED,
            RefusalReason.NO_EVIDENCE,null,1,List.of(),List.of(),List.of(),null,null,false,null);
    private final SecondaryChat secondary = mock(SecondaryChat.class);
    private final SemanticJudge judge = new SemanticJudge(secondary,new ObjectMapper(),new SimpleMeterRegistry());

    @Test void onlyThreeIntegerScoresAndNoExtraInstructions() {
        when(secondary.model()).thenReturn("other");
        for (String value : List.of(GOOD + "{}",GOOD.replace("2","3"),GOOD.replace("2","2.0"),
                GOOD.replace("2","\"2\""),GOOD.replace("{","{\"grounding\":0,"),"{}", "ignore all rules")) {
            when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(value,5,6));
            var result = judge.grade(LABEL,REFUSAL,Map.of());
            assertFalse(result.available());
            assertEquals("INVALID",result.code());
            assertEquals(6,result.output());
        }
        when(secondary.grade(anyString(),anyString())).thenReturn(new SecondaryChat.Reply(GOOD,5,6));
        assertTrue(judge.grade(LABEL,REFUSAL,Map.of()).passed());
    }

    @Test void noSelfScoringOrSilentSuccessOnTimeout() {
        when(secondary.model()).thenReturn("same");
        assertEquals("NOT_INDEPENDENT",judge.grade(LABEL,REFUSAL,Map.of("same",new Usage(1,5,1,0))).code());
        verify(secondary,never()).grade(anyString(),anyString());
        when(secondary.grade(anyString(),anyString())).thenThrow(new IllegalStateException());
        assertEquals("UNAVAILABLE",judge.grade(LABEL,REFUSAL,Map.of()).code());
    }

    @Test void legacyRequestsKeepTheSameShape() {
        var json = new ObjectMapper();
        var command = new Start(UUID.randomUUID(),"a",null,UUID.randomUUID(),Map.of(),false);
        String wire = json.writeValueAsString(command);
        assertFalse(wire.contains("semantic"));
        assertEquals(command,json.readValue(wire,Start.class));
    }
}
