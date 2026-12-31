package com.rerag.boot.telecom;

import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelecomProofTest {
    private Article article(String field,String value) {
        return Article.from(new EvidenceHit("d:"+value,1,"章节","【北山】"+field+"："+value,Map.of(),
                null,null,TrustLevel.OFFICIAL)).orElseThrow();
    }

    @Test void optionalWordsMayNotJoinSeparateQuestions() {
        var words=new FieldVocabulary("回电时限/多久*回电/多长时间*打电话");
        assertTrue(words.asksFor("多长时间师傅给我打电话","回电时限"));
        assertFalse(words.asksFor("装机要多久？我要自己回电吗","回电时限"));
        assertFalse(words.asksFor("多久123456789回电","回电时限"));
        assertThrows(IllegalArgumentException.class,()->new FieldVocabulary("回电时限/多*久*回电"));
    }

    @Test void canonicalNamesMayBeAliasesInAnotherDomain() {
        var vocabulary = new FieldVocabulary("取证要求/取什么证据\n留存材料/取证要求\n费用/价格");
        assertFalse(vocabulary.missingKnownField("取证要求",Set.of("留存材料")));
        assertTrue(vocabulary.missingKnownField("取证要求和费用",Set.of("留存材料")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "月租,每月29元,生效时间,下月生效",
        "回电时限,三小时内回电,撤单方式,联系专席",
        "通知班组,骨干班,销障条件,观察一小时"
    })
    void onlyRecoverAnOmissionWhenSecondSourceStillExists(String first, String value,
                                                          String second, String detail) throws Exception {
        var selection=mock(EvidenceSelection.class);
        var resolver=new ArticleResolver(selection);
        var query=new EvidenceQuery(new EvidenceQuery.Request("北山"+first+"和"+second,Map.of(),Instant.now(),5),
                Set.of("course"));
        var articles=List.of(article(first,value),article(second,detail));
        var all=articles.stream().map(Article::source).toList();
        var incomplete=all.subList(0,1);
        when(selection.select(query,all,3)).thenReturn(new EvidenceSelection.Selection(all,"BASE"));
        when(selection.select(query,incomplete,3)).thenReturn(new EvidenceSelection.Selection(incomplete,"BASE"));

        var reference=resolver.select(query,"北山",articles,all);
        var recovered=resolver.select(query,"北山",articles,incomplete);
        var removed=resolver.select(query,"北山",articles.subList(0,1),incomplete);

        assertEquals(0,reference.supplemented());
        assertEquals(1,recovered.supplemented());
        assertEquals(reference.result().answer(),recovered.result().answer());
        // Public markers refer to stable chunk order, independent of retrieval order.
        var citations=recovered.result().citations();
        assertEquals(reference.result().citations(),citations);
        assertEquals(2,citations.size());
        assertEquals(Set.copyOf(all),Set.copyOf(citations));
        for (var item:articles) {
            int marker=citations.indexOf(item.source())+1;
            assertTrue(recovered.result().answer().contains(item.value()+" [e"+marker+"]"));
        }
        assertEquals(RefusalReason.NO_EVIDENCE,removed.result().refusalReason());
        assertTrue(removed.result().citations().isEmpty());
    }

    @Test void rankingIsTheSelectedOrderBeforeAnySupplement() throws Exception {
        var service = mock(EvidenceSelection.class);
        var query = new EvidenceQuery(new EvidenceQuery.Request("北山月租和合约期",Map.of(),Instant.now(),5),
                Set.of("course"));
        var one = article("月租","五元。");
        var two = article("合约期","六月。");
        var pool = List.of(one.source(),two.source());
        var top = List.of(two.source());
        when(service.select(query,pool,3)).thenReturn(new EvidenceSelection.Selection(top,"COVERAGE"));
        var proof = new ArticleResolver(service).select(query,"北山",List.of(one,two),pool);
        assertEquals(pool,proof.candidates());
        assertEquals(top,proof.rankedHits());
        assertEquals(1,proof.supplemented());
        assertEquals(2,proof.result().citations().size());
    }

    @Test void missingFieldSupplementAndConflicts() throws Exception {
        var service = mock(EvidenceSelection.class);
        var query = new EvidenceQuery(new EvidenceQuery.Request("北山月费和合约期",Map.of(),Instant.now(),5),
                Set.of("course"));
        var one = article("月租","五元。");
        var two = article("合约期","六月。");
        var evidence = List.of(one.source());
        when(service.select(query,evidence,3)).thenReturn(new EvidenceSelection.Selection(evidence,"BASE"));
        var resolver = new ArticleResolver(service);
        var proof = resolver.select(query,"北山",List.of(one,two),evidence);
        assertEquals(1,proof.supplemented());
        assertEquals(2,proof.result().citations().size());
        var conflict = resolver.select(query,"北山",List.of(one,two,article("月租","七元。")),evidence);
        assertEquals(RefusalReason.CONFLICT,conflict.result().refusalReason());
        assertTrue(conflict.result().citations().isEmpty());
    }
}
