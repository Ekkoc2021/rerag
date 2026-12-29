package com.rerag.service.reasoning;

import com.rerag.service.graph.KnowledgeGraph;
import com.rerag.service.graph.KnowledgeGraph.Edge;
import com.rerag.service.graph.KnowledgeGraph.Fact;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GraphGuidanceTest {
    private final Edge first = new Edge(new Fact("甲厅", "配备", "灯具", "甲厅配备灯具"), "a:1", 1, "p1");
    private final Edge second = new Edge(new Fact("灯具", "归属", "乙组", "灯具归属乙组"), "b:1", 1, "p2");
    private final KnowledgeGraph graph = new KnowledgeGraph(List.of(first, second));

    private EvidenceHit hit(Edge edge, long version) {
        return new EvidenceHit(edge.chunk(), version, edge.anchor(), edge.fact().quote(),
                Map.of(), null, null, TrustLevel.OFFICIAL);
    }

    @Test
    void excludesRemovedEvidenceEvenFromCommunityHintsAndRenumbersTheRest() {
        for (boolean global : List.of(true, false)) {
            var hints = new GraphGuidance();
            var hits = List.of(hit(first, 1), hit(second, 1));
            hints.include(graph.search("甲厅", List.of(), global, 3, 8), global, hits);
            assertThat(hints.context(Map.of("e7", hits.getLast()))).contains("e7", "乙组",
                    global ? "社群" : "第 2 跳").doesNotContain("甲厅", "b:1");
        }
    }

    @Test
    void cannotTransferHintsAcrossVersionsOrRequests() {
        var hints = new GraphGuidance();
        var stale = hit(first, 2);
        hints.include(graph.search("甲厅", List.of(), false, 2, 2), false, List.of(stale));
        assertThat(hints.context(Map.of("e1", stale))).isEmpty();
        assertThat(new GraphGuidance().context(Map.of("e1", hit(first, 1)))).isEmpty();
    }
}
