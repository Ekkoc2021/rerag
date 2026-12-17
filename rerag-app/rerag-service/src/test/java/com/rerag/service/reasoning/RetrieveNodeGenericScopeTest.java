package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.rerag.service.reasoning.testsupport.RecordingEvidenceRetrieverTestDouble;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RetrieveNodeGenericScopeTest {

    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");
    private static final RequestScope TRAVEL = new RequestScope(
            Map.of("city", "Tbilisi", "employeeLevel", "gold"), AS_OF, Set.of("travel"));

    @Test
    void retrieveNodeIgnoresPlannerProductWhenScopeSchemaDisallowsProduct() {
        RecordingEvidenceRetrieverTestDouble retriever =
                new RecordingEvidenceRetrieverTestDouble(new InMemoryEvidenceIndex());
        EvidenceQuery.Request planned = new EvidenceQuery.Request("Tbilisi 餐费",
                Map.of("city", "Tbilisi", "employeeLevel", "gold", "product", "B"), AS_OF, 5);
        Map<String, Object> values = baseState();
        values.put(ReasoningStateKeys.SUB_QUESTIONS,
                List.of(new SubQuestion("sq-1", "餐费", planned)));

        new RetrieveNode(retriever).apply(new OverAllState(values));

        assertThat(retriever.queries()).singleElement().satisfies(query ->
                assertThat(query.request().dimensions())
                        .containsEntry("city", "Tbilisi")
                        .containsEntry("employeeLevel", "gold")
                        .doesNotContainKey("product"));
    }

    @Test
    void planFallbackIgnoresGapProductWhenScopeSchemaDisallowsProduct() {
        QueryPlanner failing = (question, scope, supplemental) -> {
            throw new LlmResponseException("bad plan");
        };
        EvidenceQuery.Request gapCriteria = new EvidenceQuery.Request("补充餐费检索",
                Map.of("city", "Tbilisi", "employeeLevel", "gold", "product", "B"), AS_OF, 5);
        Map<String, Object> values = baseState();
        values.put(ReasoningStateKeys.QUESTION, "餐费多少？");
        values.put(ReasoningStateKeys.ASSESSMENTS,
                List.of(new Assessment.Gap(gapCriteria)));

        Map<String, Object> update = new PlanNode(failing).apply(new OverAllState(values));

        @SuppressWarnings("unchecked")
        List<SubQuestion> plan = (List<SubQuestion>) update.get(ReasoningStateKeys.SUB_QUESTIONS);
        assertThat(plan).singleElement().satisfies(subQuestion ->
                assertThat(subQuestion.criteria().dimensions())
                        .doesNotContainKey("product"));
    }

    private static Map<String, Object> baseState() {
        Map<String, Object> values = new LinkedHashMap<>(
                ReasoningGraph.initialState(new ReasoningRequest("餐费多少？", TRAVEL)));
        values.put(ReasoningStateKeys.SCOPE, TRAVEL);
        return values;
    }
}
