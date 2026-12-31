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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Test void anUnsupportedClauseCannotBeSkippedEvenIfAnotherFieldWasMatched() throws Exception {
        var contradictory = ASK.replace(
                "{\"index\":1,\"kind\":\"ASK\",\"ids\":[1]}",
                "{\"index\":1,\"kind\":\"MISSING\",\"ids\":[]}");
        var answer = resolve("山谷今天买了几张票，取件地点",new IntentCoverage(JSON,(s,d)->contradictory));
        assertEquals(RefusalReason.NO_EVIDENCE,answer.refusal());
        assertTrue(answer.result().citations().isEmpty());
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

    @ParameterizedTest
    @ValueSource(strings={"用户刚刚咨询山谷，取件地点？","工单中提到山谷，入场费和取件地点？","我想了解山谷的取件地点"})
    void transparentIntroductionsDoNotRequireInference(String question) throws Exception {
        var interpreter = new IntentCoverage(JSON,(s,d)->fail("unexpected call"));
        assertEquals("LITERAL",resolve(question,interpreter).interpretation());
    }

    @ParameterizedTest
    @ValueSource(strings={"请问几时开门，山谷取件地点？","山谷收费多高，取件地点？",
            "想取消山谷，取件地点？","山谷的取件地点和山谷的入场费？","今天遇到山谷，取件地点在哪栋楼？"})
    void unknownWordsCannotDisappearBehindARecognizedName(String question) throws Exception {
        assertFalse(new FieldVocabulary("取件地点\n入场费").explicitRequest(question,"山谷",Set.of("取件地点","入场费")));
    }

    @Test void completeLookupsRespectRankerExperimentsAndMissingCandidates() throws Exception {
        var selector = mock(EvidenceSelection.class);
        var resolver = new ArticleResolver(selector);
        var query = new EvidenceQuery(new EvidenceQuery.Request("同事提到山谷，取件地点？",
                Map.of(),Instant.EPOCH,5),Set.of("course"));
        var all = OPTIONS.stream().map(Article::source).toList();
        var interpreter = new IntentCoverage(JSON,(s,d)->fail("unexpected inference"));
        when(selector.canUseDirectLookup()).thenReturn(true);
        var direct = resolver.select(query,"山谷",OPTIONS,all,interpreter,false);
        assertEquals("DIRECT",direct.ranking());
        assertEquals(List.of(OPTIONS.getLast().source()),direct.result().citations());

        var partial = all.subList(0,1);
        when(selector.select(query,partial,3))
                .thenReturn(new EvidenceSelection.Selection(partial,"BASE"));
        var repaired = resolver.select(query,"山谷",OPTIONS,partial,interpreter,false);
        assertEquals(1,repaired.supplemented());
        assertEquals(direct.result().answer(),repaired.result().answer());

        when(selector.canUseDirectLookup()).thenReturn(false);
        when(selector.select(query,all,3))
                .thenReturn(new EvidenceSelection.Selection(all,"SHADOW"));
        assertEquals("SHADOW",resolver.select(query,"山谷",OPTIONS,all,interpreter,false).ranking());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "每周能使用几次,每周可使用十五分钟,true",
            "每次能用几分钟,每个账号最多三次,true",
            "能申请多少次,最多受理十个项目,true",
            "能交几笔,每天最高300元,true",
            "可保留多少份,最多保留3份,false",
            "可用几分钟,最多使用一小时,false",
            "需要几个小时,需等待三十分钟,false",
            "多少次需要复查,每四次复查一次,false",
            "能使用几天,当月有效,false",
            "多少GB,限用两小时,true",
            "领多少个,最多可领取两台,false",
            "多长时间,服务扣费五元,false"
    })
    void distinguishDimensionsWithoutConvertingValues(String question, String source, boolean mismatch) {
        assertEquals(mismatch,RequestedMeasure.contradicts(question,List.of(source)));
    }

    @Test void aDifferentClauseCannotSupplyTheMissingUnit() throws Exception {
        var intent=new IntentCoverage(JSON,(system,data)->ASK);
        var scoped=new EvidenceQuery(new EvidenceQuery.Request("山谷每周能来几次，领几张票",
                Map.of(),Instant.EPOCH,4),Set.of("course"));
        var items=List.of(article("停留限制","每周总计九十分钟"),article("领票限制","每次两张且最多三次"));
        var proof=new ArticleResolver(null).select(scoped,"山谷",items,List.of(),intent,true);
        assertEquals("SEMANTIC_MEASURE_MISMATCH",proof.interpretation());
        assertEquals(RefusalReason.NO_EVIDENCE,proof.refusal());
        assertTrue(proof.result().citations().isEmpty());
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
