package com.rerag.boot.telecom;

import com.rerag.boot.telecom.EvidenceSelection.*;
import com.rerag.service.retrieval.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TelecomSelectionTest {
    private static Candidate candidate(String id, double relevance, String field) {
        var hit = new EvidenceHit(id,1,"条款","【港口】"+field+"：样例。",Map.of(),null,null,TrustLevel.OFFICIAL);
        return new Candidate(hit,new double[]{1},relevance,field);
    }

    @Test void distinctMandatoryFactsBeforeDiversity() {
        var first = candidate("a",1,"费用");
        var other = candidate("b",.9,"费用");
        var exception = candidate("c",.2,"限制");
        var list = List.of(first,other,exception);
        assertEquals(List.of(first.hit(),other.hit()),EvidenceSelection.pick(list,2,Mode.MMR));
        assertEquals(List.of(first.hit(),exception.hit()),EvidenceSelection.pick(list,2,Mode.COVERAGE));
        assertEquals("限制",Article.from(exception.hit()).orElseThrow().field());
    }

    @Test void neverTreatAnExperienceNoteAsAnOfficialRecord() {
        var hit = new EvidenceHit("a",1,"条款","【港口】价格：二元。",Map.of(),null,null,TrustLevel.EXPERIENCE);
        assertTrue(Article.from(hit).isEmpty());
    }
}
