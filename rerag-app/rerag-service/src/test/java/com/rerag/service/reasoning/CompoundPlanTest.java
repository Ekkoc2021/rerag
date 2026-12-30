package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CompoundPlanTest {
    @Test void pairedRetrievalPinsTimeAndScopeAndKeepsTheSubject() {
        var scope = ReasoningFixtures.shopScope(Set.of("team1", "team2"));
        var plan = CompoundPlan.split("专线在柜台的资费和内部升级受理人分别是什么？", scope, 5);
        assertThat(plan).extracting(SubQuestion::text).containsExactly("专线在柜台的资费", "专线的内部升级受理人是什么？");
        assertThat(plan).allSatisfy(q -> {
            assertThat(q.criteria().dimensions()).isEqualTo(scope.dimensions());
            assertThat(q.criteria().asOf()).isEqualTo(scope.asOf());
            assertThat(q.criteria().limit()).isEqualTo(5);
        });
    }

    @Test void noScopeExpansionForConditionalOrSingleSpaceQuestions() {
        var scope = ReasoningFixtures.shopScope(Set.of("team1","team2"));
        assertThat(CompoundPlan.split("如果断电，内部如何联系？", scope, 4)).isEmpty();
        assertThat(CompoundPlan.split("网络故障向前台提供什么，内部由哪个组受理？",
                ReasoningFixtures.shopScope(Set.of("team1")), 5)).isEmpty();
    }

    @Test void onlyLeadingCourseOrderIsRephrasedAndQuantitiesStillFail() {
        var hit = new EvidenceHit("doc:a",1,"L1","先检查索引",Map.of(),null,null, TrustLevel.OFFICIAL);
        var answer = new AnswerDraft.Answered("第一个步骤是检查索引[e1]。",List.of(hit));
        var normalized = (AnswerDraft.Answered) CourseQuantities.order("第一步做什么？",answer);
        assertThat(normalized.text()).isEqualTo("首先检查索引[e1]。");
        var amount = new AnswerDraft.Answered("第一个月支付五元[e1]。",List.of(hit));
        assertThat(CourseQuantities.order("先做什么？", amount)).isEqualTo(amount);
        assertThat(AnswerVerifier.verify(amount.text(),List.of(hit),List.of(hit),true).verified()).isFalse();
    }
}
