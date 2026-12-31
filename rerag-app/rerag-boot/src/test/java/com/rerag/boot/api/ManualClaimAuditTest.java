package com.rerag.boot.api;

import com.rerag.service.reasoning.*;
import com.rerag.service.reasoning.GroundedGeneration.Requirement;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import static com.rerag.boot.api.ManualClaimAudit.*;
import static org.junit.jupiter.api.Assertions.*;

class ManualClaimAuditTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EvidenceHit one = hit("a","负责人","仅调度员可取消预约");
    private final EvidenceHit two = hit("b","时间","工作日");
    private final List<EvidenceHit> citations = List.of(one,two);
    private final List<Requirement> facts = List.of(new Requirement("负责人","仅调度员可取消预约",one),
            new Requirement("时间","工作日",two));
    private static final String ANSWER = "时间是工作日[2]。仅调度员可取消预约[1]。";
    private static final String REPORT = """
            {"complete":true,"checks":[{"citation":2,"verdict":"SUPPORTED"},{"citation":1,"verdict":"SUPPORTED"}]}
            """;

    private static EvidenceHit hit(String id, String field, String value) {
        return new EvidenceHit("doc:"+id,1,"章","【试点】"+field+"："+value+"。",
                Map.of(),null,null,TrustLevel.OFFICIAL);
    }

    @Test void serverOwnsTheWholeEvidenceEvenForShortValuesAndReorderedClaims() {
        var claims = bind(ANSWER,citations,facts);
        assertEquals(2,claims.size());
        assertEquals("工作日",claims.getFirst().original());
        assertEquals("仅调度员可取消预约",claims.getLast().original());
        assertEquals(Decision.SUPPORTED,parse(json,REPORT,claims));
        assertEquals(Decision.CONTRADICTED,parse(json,REPORT.replace("SUPPORTED","REJECT"),claims));
        assertEquals(Decision.INCOMPLETE,parse(json,REPORT.replace("true","false"),claims));
    }

    @ParameterizedTest
    @ValueSource(strings={"仅调度员可取消预约[1]。","时间是工作日[2]。时间是工作日[2]。",
            "时间是工作日[1]。仅调度员可取消预约[2]。","时间是工作日[2]。可取消预约[1]。","无出处[9]。"})
    void rejectUnboundOrShortenedInputBeforeSendingItToTheModel(String bad) {
        assertTrue(bind(bad,citations,facts).isEmpty());
    }

    @Test void invalidJudgeContractsNeverCountAsSupport() {
        for (var bad:List.of("{}",REPORT+"{}",REPORT.replace("2","1"),REPORT.replace("2","2.4"),
                REPORT.replace("true","\"true\""),REPORT.replace("2","\"2\""),
                REPORT.replace("true","false,\"complete\":true"),
                REPORT.replace("SUPPORTED","YES"),REPORT.replace("true","null"),REPORT.replace("true","true,\"extra\":1"))) {
            assertEquals(Decision.FORMAT,parse(json,bad,bind(ANSWER,citations,facts)));
        }
    }

    @Test void outagesAndCancellationAreNotContradictions() {
        var answer = new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,1,List.of(),
                List.of(new Assessment.Sufficient(citations)),citations,ANSWER,null,false,null);
        assertEquals(Decision.UNAVAILABLE,review("提问","试点",answer,facts,json,
                data -> {throw new IllegalStateException("offline");}));
        assertThrows(CancellationException.class,() -> review("提问","试点",answer,facts,json,
                data -> {throw new CancellationException();}));
    }
}
