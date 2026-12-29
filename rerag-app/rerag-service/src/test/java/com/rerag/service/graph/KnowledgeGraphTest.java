package com.rerag.service.graph;

import com.rerag.service.graph.KnowledgeGraph.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class KnowledgeGraphTest {
    private Edge edge(String name, String left, String right) {
        return new Edge(new Fact(left, "连接", right, left + "连接" + right), name, 1, "L1");
    }

    private final List<Edge> edges = List.of(edge("a", "星桥", "M42"), edge("b", "m42", "维修组"),
            edge("c", "维修组", "工单台"), edge("d", "仓库", "钥匙"));

    @Test void multiHopLinksAcrossCaseAndWidthWithoutCrossingComponents() {
        var graph = new KnowledgeGraph(edges);
        assertThat(graph.search("星桥", List.of(), false, 1, 10).selected()).containsExactly("a");
        assertThat(graph.search("星桥", List.of(), false, 3, 10).selected()).containsExactly("a", "b", "c");
        assertThat(graph.search("Ｍ４２", List.of(), false, 1, 10).selected()).containsExactly("a", "b");
        assertThat(graph.search("工单台", List.of(), false, 4, 2).selected()).containsExactly("c", "b");
    }

    @Test void globalReportsCoverSeparateCommunitiesWithBoundedBudget() {
        var result = new KnowledgeGraph(edges).search("各组", List.of(), true, 3, 8);
        assertThat(result.communities()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(result.selected()).containsExactlyInAnyOrder("a","b","c","d");
        assertThat(result.communities()).allSatisfy(group ->
                assertThat(group.report()).isNotEmpty().hasSizeLessThanOrEqualTo(6));
    }

    @Test void removingABridgeIsDifferentFromHidingItsCitation() {
        var graph = new KnowledgeGraph(List.of(edges.get(0), edges.get(2)));
        assertThat(graph.search("星桥", List.of(), false, 4, 20).selected()).containsExactly("a");
        assertThat(graph.search("unknown", List.of(), false, 4, 20).selected()).isEmpty();
        assertThat(graph.search("unknown", List.of("c"), false, 4, 20).selected()).containsExactly("c");
        assertThat(new KnowledgeGraph(List.of()).search("星桥", List.of(), true, 3, 5).selected()).isEmpty();
    }

    @Test void cyclesAreBoundedAndReverseTravelPreservesOriginalDirection() {
        var input = new java.util.ArrayList<>(edges);
        input.add(edge("e", "维修组", "星桥"));
        var graph = new KnowledgeGraph(input);
        var result = graph.search("工单台", List.of(), false, 4, 10);
        assertThat(result.path()).hasSize(4);
        assertThat(result.path().getFirst().edge().fact().subject()).isEqualTo("维修组");
        assertThatThrownBy(() -> graph.search("x", List.of(), false, 5, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
