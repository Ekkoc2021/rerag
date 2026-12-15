package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.reasoning.testsupport.ScriptedEvidenceAssessorTestDouble;
import com.rerag.service.reasoning.testsupport.ScriptedQueryPlannerTestDouble;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReasoningGraphStateIsolationTest {

    @Test
    void consecutiveRunsShareNoCheckpointState() {
        InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();
        var currentShop = ReasoningFixtures.tariff("current-shop", ReasoningFixtures.SHOP,
                ReasoningFixtures.TODAY, ReasoningFixtures.TOMORROW, "30 GEL");
        index.upsert(currentShop);

        String question = "A 套餐在营业厅办理多少钱？";
        var search = ReasoningFixtures.criteria(question, ReasoningFixtures.SHOP);
        var subQuestion = ReasoningFixtures.subQuestion("sq-1", question, search);
        var planner = new ScriptedQueryPlannerTestDouble(List.of(subQuestion), List.of(subQuestion));
        var assessor = new ScriptedEvidenceAssessorTestDouble(
                new Assessment.Sufficient(List.of(currentShop.hit())),
                new Assessment.Sufficient(List.of(currentShop.hit())));
        var graph = new ReasoningGraph(planner, assessor, index, ReasoningFixtures.answeringWithAllEvidence());

        assertThat(graph.compiled().compileConfig.checkpointSaver()).isEmpty();

        ReasoningResult first = graph.run(ReasoningFixtures.request(question, ReasoningFixtures.RETAIL));
        ReasoningResult second = graph.run(ReasoningFixtures.request(question, ReasoningFixtures.RETAIL));

        assertThat(first.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(second.outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(first.citations()).containsExactly(currentShop.hit());
        assertThat(second.citations()).containsExactly(currentShop.hit());
        assertThat(graph.compiled().compileConfig.checkpointSaver()).isEmpty();
    }
}
