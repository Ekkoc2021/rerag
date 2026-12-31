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

    @Test void canonicalNamesMayBeAliasesInAnotherDomain() {
        var vocabulary = new FieldVocabulary("取证要求/取什么证据\n留存材料/取证要求\n费用/价格");
        assertFalse(vocabulary.missingKnownField("取证要求",Set.of("留存材料")));
        assertTrue(vocabulary.missingKnownField("取证要求和费用",Set.of("留存材料")));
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
