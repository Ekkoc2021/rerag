package com.rerag.service.reasoning;

import static com.alibaba.cloud.ai.graph.StateGraph.END;
import static com.alibaba.cloud.ai.graph.StateGraph.START;
import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GraphApiBaselineTest {

    @Test
    void followsConditionalEdgeUntilConditionIsMet() throws Exception {
        StateGraph graph = new StateGraph("baseline", () -> Map.of("count", KeyStrategy.REPLACE))
                .addNode("increment", node_async(state -> Map.of("count", state.value("count", 0) + 1)))
                .addEdge(START, "increment")
                .addConditionalEdges("increment", edge_async(state -> state.value("count", 0) < 3 ? "again" : "done"),
                        Map.of("again", "increment", "done", END));

        CompiledGraph compiled = graph.compile();
        RunnableConfig config = RunnableConfig.builder().threadId("baseline-1").build();
        Optional<OverAllState> result = compiled.invoke(Map.of("count", 0), config);

        assertThat(result).isPresent();
        assertThat(result.get().value("count", 0)).isEqualTo(3);
    }
}
