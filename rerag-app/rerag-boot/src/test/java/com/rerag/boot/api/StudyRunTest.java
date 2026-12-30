package com.rerag.boot.api;

import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.*;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StudyRunTest {
    private static EvidenceHit hit(String id) {
        return new EvidenceHit(id, 2, "line", "文".repeat(480), Map.of(), null, null, TrustLevel.OFFICIAL);
    }

    @Test void explainsFullRankBeforeCutoffAndDoesNotInventScores() {
        var a = hit("a");
        var b = hit("b");
        var list = new Rankings(List.of(a,b), List.of(b), List.of(b,a), List.of(a), true, "OK");
        var rows = StudyRun.rows(list, new ScoreSheet(), 20);
        assertThat(rows.getFirst().id()).isEqualTo("b@2");
        assertThat(rows.getFirst().rrf()).isEqualTo(1d/22+1d/21);
        assertThat(rows.getFirst().ranked()).isNull();
        assertThat(rows.getLast().ranked()).isOne();
        assertThat(rows.getLast().bm25()).isNull();
        assertThat(rows.getLast().preview()).hasSize(320);
    }

    @Test void skipsFusionOnVectorFailure() {
        var h = List.of(hit("a"));
        var ranks = new Rankings(h, List.of(), h, h, false, "SKIPPED");
        var row = StudyRun.rows(ranks, new ScoreSheet(), 60).getFirst();
        assertThat(row.rrf()).isNull();
        assertThat(row.dense()).isNull();
        assertThat(row.lexical()).isOne();
    }
}
