package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VenueComparisonTest {
    private static final String PLAN = "工作日二十人会议，比较绿茵厅和梧桐厅容量并给出各自每小时租金。";
    private static final String ONE = "初春园区绿茵厅可容纳 15 人，工作日每小时租金 65 元，含投影设备使用费。";
    private static final String TWO = "初春园区梧桐厅可容纳 30 人，工作日每小时租金 140 元。";

    private static EvidenceHit hit(String id, String text) {
        return new EvidenceHit(id, 1, "L1", text, Map.of("topic",id), null, null, TrustLevel.OFFICIAL);
    }

    @Test void copiesConditionsAndBindsTheCorrectCitationRegardlessOfRetrievalOrder() {
        var rows = List.of(hit("a",TWO), hit("z",ONE));
        var draft = VenueComparison.extract(PLAN, rows).orElseThrow();
        assertThat(draft.text()).isEqualTo(ONE.replace("。","[e2]。") + TWO.replace("。","[e1]。"));
        assertThat(AnswerVerifier.verify(draft.text(),draft.citedEvidence(),rows).verified()).isTrue();
    }

    @Test void leavesOtherTasksAndUntrustedRowsToTheUsualPipeline() {
        var one = hit("a",ONE);
        for (String text : List.of(TWO.replace("初春","晚春"), TWO.replace("梧桐厅","绿茵厅"),
                TWO.replace("工作日","节假日"), TWO + "另有附加费。", TWO.replace("元","美元"))) {
            assertThat(VenueComparison.extract(PLAN,List.of(one,hit("b",text)))).isEmpty();
        }
        var note = new EvidenceHit("b", 1, "L1", TWO, Map.of(), null, null, TrustLevel.EXPERIENCE);
        assertThat(VenueComparison.extract(PLAN,List.of(one,note))).isEmpty();
        assertThat(VenueComparison.extract(PLAN,List.of(one))).isEmpty();
        for (String question : List.of(PLAN + "有空位吗？", PLAN.replace("工作日","周末"),
                PLAN.replace("梧桐厅","新馆"), PLAN + "再算总价")) {
            assertThat(VenueComparison.extract(question,List.of(one,hit("b",TWO)))).isEmpty();
        }
    }
}
