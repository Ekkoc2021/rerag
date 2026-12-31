package com.rerag.service.reasoning;

import com.rerag.service.retrieval.*;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import org.springframework.ai.chat.client.ChatClient;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class GroundedGenerationTest {
    private final EvidenceHit deadline=source("a","回电窗口","登记后两小时内回电");
    private final EvidenceHit close=source("b","完成要求","链路稳定二十分钟后销障");
    private final List<EvidenceHit> hits=List.of(deadline,close);
    private final Map<EvidenceHit,String> required=Map.of(
            deadline,"登记后两小时内回电",close,"链路稳定二十分钟后销障");

    private static EvidenceHit source(String id,String key,String value) {
        return new EvidenceHit("doc:"+id,1,key,"【虚拟网点】"+key+"："+value+"。",
                Map.of(),null,null,TrustLevel.OFFICIAL);
    }

    @Test void approvedOriginalQuantitiesAreLocalToTheirOwnSentence() {
        String answer="关于通知，要求「登记后两小时内回电」[e1]。不承诺恢复时限，只说明「链路稳定二十分钟后销障」[e2]。";
        assertFalse(AnswerVerifier.verify(answer,hits,hits,true).verified());
        assertEquals(hits,GroundedGeneration.verify(answer,hits,hits,required).citations());
    }

    @Test void onlyVerbatimChineseQuantityRepetitionsOnTheSameCitationAreAccepted() {
        String answer="两小时内回电，依据为「登记后两小时内回电」[e1]。无法保证二十分钟内恢复，依据为「链路稳定二十分钟后销障」[e2]。";
        assertTrue(GroundedGeneration.verify(answer,hits,hits,required).verified());
        for (var wrong:List.of("二十分钟","两个月","三小时","十二小时","两天"))
            assertFalse(GroundedGeneration.verify(answer.replaceFirst("两小时",wrong),hits,hits,required).verified());
        assertEquals("二十分钟",AnswerVerifier.checkedRepetitions("二十分钟","一百二十分钟"));
    }

    @ParameterizedTest
    @ValueSource(strings={
        "「登记后两小时内回电」[e1]。",
        "「登记后两小时内回电」[e1]。「登记后两小时内回电」[e1]。",
        "「登记后两小时内回电」[e2]。「链路稳定二十分钟后销障」[e1]。",
        "「登记后两天内回电」[e1]。「链路稳定二十分钟后销障」[e2]。",
        "「登记后两小时内回电」[e1]。「链路稳定二十分钟后销障」[e9]。",
        "「登记后两小时内回电」[e1]。「稳定二十分钟后销障」[e2]。",
        "另加十元「登记后两小时内回电」[e1]。「链路稳定二十分钟后销障」[e2]。",
        "「登记后两小时内回电」[e1]。「链路稳定二十分钟后销障」[e2]。承诺免费。",
        "「登记后两小时内回电」[e1]。必须在99小时内完成「链路稳定二十分钟后销障」[e2]。"
    })
    void cannotBorrowOrModifyFacts(String answer) {
        var failure=GroundedGeneration.verify(answer,hits,hits,required);
        assertFalse(failure.verified());
        assertTrue(failure.citations().isEmpty());
    }

    private LlmAnswerGenerator writer(String response) {
        var stub=new StubChatModel(response);
        return new LlmAnswerGenerator(ChatClient.create(stub.model()));
    }

    @Test void modelWritesExplanationsAndServerBindsValuesAndMarkersById() {
        var author=writer("""
                {"refused":false,"reason":"","claims":[
                    {"text":"不保证修复时间","evidenceIds":["e2"]},
                    {"text":"登记后两小时内回电","evidenceIds":["e1"]}]}
                """);
        var draft=(AnswerDraft.Answered)author.generateQuoted("咨询",hits,required,false);
        var check=GroundedGeneration.verify(draft.text(),draft.citedEvidence(),hits,required);
        assertTrue(check.verified());
        assertEquals("不保证修复时间，依据为「链路稳定二十分钟后销障」[e2]。登记后两小时内回电[e1]。",
                GroundedGeneration.render(draft.text()));
    }

    @Test void noFillingMissingClaimsWithAnExtractiveFallback() {
        var author=writer("""
                {"refused":false,"reason":"","claims":[{"text":"核验后通知","evidenceIds":["e1"]}]}
                """);
        assertThrows(LlmResponseException.class,()->author.generateQuoted("咨询",hits,required,true));
    }

    @Test void evidenceMayNotBeManufactured() {
        assertThrows(IllegalArgumentException.class,()->
                new GroundedGeneration.Requirement("时限","四天",deadline));
    }
}
