package com.rerag.boot.telecom;

import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.retrieval.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class TelecomIntentTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String ASK="""
            {"complete":true,"parts":[{"index":1,"kind":"ASK","ids":[1]},
                                      {"index":2,"kind":"ASK","ids":[2]}]}
            """;
    private static final List<Article> OPTIONS=List.of(article("入场费","五元"),article("取件地点","大厅前台"));

    private static Article article(String field,String answer) {
        var hit=new EvidenceHit("d:"+field,1,field,"【山谷】"+field+"："+answer+"。",Map.of(),
                null,null,TrustLevel.OFFICIAL);
        return Article.from(hit).orElseThrow();
    }

    private static ArticleResolver.Proof resolve(String question,IntentCoverage interpreter) throws Exception {
        var scope=new EvidenceQuery(new EvidenceQuery.Request(question,Map.of(),Instant.EPOCH,4),Set.of("course"));
        return new ArticleResolver(null).select(scope,"山谷",OPTIONS,List.of(),interpreter,true);
    }

    @Test void aSingleLiteralHitCannotHideAnUnresolvedQuestion() throws Exception {
        var intent=new IntentCoverage(JSON,(system,data)->ASK);
        var proof=resolve("山谷进去要多少，取件地点呢",intent);
        assertEquals("SEMANTIC_MATCHED",proof.interpretation());
        assertEquals(OPTIONS,proof.claims());
        assertEquals(OPTIONS,resolve("山谷进去要多少，到哪领",intent).claims());
    }

    @Test void topicOverlapRequiresCompleteInterpretationAndCannotMaskAnExplicitRequest() {
        var dictionary=new FieldVocabulary("配送/快递\n取件地点/在哪领\n月费/每月交多少");
        var all=List.of(article("取件地点","配送站前台"));
        var selected=Set.of("取件地点");
        assertTrue(dictionary.missingKnownField("配送到了去哪领",selected));
        assertFalse(dictionary.missingKnownField("配送到了去哪领",selected,all));
        assertTrue(dictionary.missingKnownField("配送和取件地点",selected,all));
        assertTrue(dictionary.missingKnownField("配送，另外在哪儿取",selected,all));
        assertTrue(dictionary.missingKnownField("月费怎么交，另外在哪儿取",selected,all));
    }

    @Test void unsuitableArticleAndUnboundedPlansFailBeforeGeneration() throws Exception {
        var query=new EvidenceQuery(new EvidenceQuery.Request("山谷取件地点",Map.of(),Instant.EPOCH,4),Set.of("course"));
        var resolver=new ArticleResolver(null);
        for (String value:List.of("[e1]","「前台」","。")) {
            var articles=List.of(article("取件地点",value));
            assertEquals(RefusalReason.CONFLICT,resolver.select(query,"山谷",articles,List.of(),null,true).refusal());
        }
        var many=new ArrayList<Article>();
        for (int i=0;i<7;i++) many.add(article("位置"+i,"前台"));
        var request=new EvidenceQuery.Request("山谷位置0位置1位置2位置3位置4位置5位置6",Map.of(),Instant.EPOCH,8);
        assertEquals(RefusalReason.CONFLICT,resolver.select(new EvidenceQuery(request,Set.of("course")),
                "山谷",many,List.of(),null,true).refusal());
    }

    @Test void fastPathDoesNotSpendOrSendAnything() throws Exception {
        var intent=new IntentCoverage(JSON,(system,data)->fail("unexpected remote call"));
        assertEquals("LITERAL",resolve("山谷的入场费和取件地点分别是什么？",intent).interpretation());
    }

    @ParameterizedTest
    @ValueSource(strings={
        "{}","bad json","{\"complete\":true,\"parts\":[]}",
        "{\"complete\":true,\"parts\":[{\"index\":1,\"kind\":\"ASK\",\"ids\":[1]}]}"
    })
    void partialAndInvalidContractsCannotFallBackToTheFirstAnswer(String broken) throws Exception {
        var proof=resolve("山谷进门多少钱，取件地点呢",new IntentCoverage(JSON,(s,d)->broken));
        assertEquals(RefusalReason.REFLECTION_UNAVAILABLE,proof.result().refusalReason());
        assertTrue(proof.result().degraded());
        assertTrue(proof.result().citations().isEmpty());
    }

    @Test void noInventedIdsAndNoSwallowingCancellation() throws Exception {
        for (var raw:List.of(ASK+"{}",ASK.replace("[2]","[77]"),ASK.replace("[2]","[2,2]"),
                ASK.replace("index\":2","index\":1"))) {
            assertEquals(RefusalReason.REFLECTION_UNAVAILABLE,
                    resolve("山谷进门多少钱，顺便说说去哪取",new IntentCoverage(JSON,(s,d)->raw)).refusal());
        }
        assertEquals(RefusalReason.NO_EVIDENCE,resolve("山谷入场费，顺便说说周边停车价格",
                new IntentCoverage(JSON,(s,d)->ASK.replace("true","false"))).refusal());
        assertThrows(CancellationException.class,()->resolve("山谷进门要交多少钱",
                new IntentCoverage(JSON,(s,d)->{throw new CancellationException();})));
    }
}
