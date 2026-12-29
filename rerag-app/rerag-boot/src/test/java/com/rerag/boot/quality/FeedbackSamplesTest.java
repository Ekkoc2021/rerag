package com.rerag.boot.quality;

import com.rerag.boot.api.FeedbackSnapshot.*;
import com.rerag.boot.quality.FeedbackSamples.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static com.rerag.boot.quality.FeedbackSamples.*;
import static org.junit.jupiter.api.Assertions.*;

class FeedbackSamplesTest {
    private final Mark positive=new Mark("guide:1",2,"应按新价",true);
    private final Mark negative=new Mark("guide:2",2,"",false);
    private final Replay replay=new Replay("strategy","model","prompt","旧价","",
            List.of(new Search("价格",List.of(new Passage("guide:1",2,"#L1","应按新价办理"),
                    new Passage("guide:2",2,"#L2","仅限老用户")))),List.of(),List.of(),"");

    private Item item(boolean consent) {
        return new Item("id",Instant.EPOCH,"价格","ANSWER_READY",null,false,false,30,
                Map.of(),Set.of("retail"),Instant.EPOCH.toString(),false,"WRONG","","",consent,
                replay,List.of(),0,null,null);
    }
    private Label label(List<Mark> marks,boolean pair,int rev) {
        return new Label("id",Instant.EPOCH,rev,Cause.GENERATION,"已比对","价格","新价",null,
                List.of("新价"),marks,pair,true);
    }

    @Test void noConsentAndStaleRevisionsAreBlocked() {
        assertThrows(ResponseStatusException.class,()->verify(item(false),label(List.of(positive),false,0)));
        assertThrows(ResponseStatusException.class,()->verify(item(true),label(List.of(positive),false,2)));
    }
    @Test void onlyVerifiedVerbatimEvidenceCanEnterSet() {
        for (Mark invalid:List.of(new Mark("guide:1",3,"应按新价",true),new Mark("guide:3",2,"应按新价",true),
                new Mark("guide:1",2,"假的原文",true),new Mark("guide:1",2,"新价",true))) {
            assertThrows(ResponseStatusException.class,()->verify(item(true),label(List.of(invalid),false,0)));
        }
        assertThrows(ResponseStatusException.class,()->verify(item(true),label(List.of(positive,positive),true,0)));
    }
    @Test void trainingFormatsRequireDifferentSupervision() {
        var sample=verify(item(true),label(List.of(positive,negative),true,0));
        assertEquals(2L,sample.example().versions().get("guide"));
        var batch=List.of(sample);
        for (Format format:Format.values()) assertEquals(format==Format.RERANKER?2:1,rows(batch,format).size());
        assertEquals("旧价",sample.rejected());
        var single=List.of(verify(item(true),label(List.of(positive),false,0)));
        assertTrue(rows(single,Format.DPO).isEmpty());
        assertTrue(rows(single,Format.EMBEDDING).isEmpty());
        assertTrue(rows(single,Format.RERANKER).isEmpty());
    }
    @Test void refusalOnlyBecomesARegressionTest() {
        var refusal=new Label("id",Instant.EPOCH,0,Cause.REFUSAL,"该拒答","价格","","NO_EVIDENCE",
                List.of(),List.of(),false,true);
        var batch=List.of(verify(item(true),refusal));
        for (Format format:Format.values()) assertEquals(format==Format.REGRESSION?1:0,rows(batch,format).size());
    }
    @Test void rawPersonalDataCannotBeApproved() {
        for (String text:List.of("13800138000","user@example.org","Bearer abcde","sk-abcdefghijklmnop"))
            assertThrows(ResponseStatusException.class,()->safe(text));
    }
    @Test void diagnosticsDistinguishNoSnapshotRefusalAndCache() {
        assertEquals(Cause.OTHER,diagnose(false,null,null,false,false,null).cause());
        assertEquals(Cause.OTHER,diagnose(false,null,null,false,true,replay).cause());
        assertEquals(Cause.REFUSAL,diagnose(false,null,"NO_EVIDENCE",false,false,replay).cause());
        assertEquals(Cause.SERVICE,diagnose(false,null,null,true,false,replay).cause());
        assertEquals(Cause.OK,diagnose(true,null,null,false,false,replay).cause());
    }
    @Test void canaryAssignmentIsStableAndBounded() {
        for(int i=0;i<1000;i++) {
            int result=FeedbackRollout.bucket("primary","user"+i);
            assertTrue(result>=0 && result<100);
            assertEquals(result,FeedbackRollout.bucket("primary","user"+i+" "));
        }
    }
}
