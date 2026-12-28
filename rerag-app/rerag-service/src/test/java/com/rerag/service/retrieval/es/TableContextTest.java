package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class TableContextTest {
    private static IndexedChunk row(int line, String text) {
        return new IndexedChunk(new EvidenceHit("doc:" + line,1,"费用#L"+line+"-L"+line,text,
                Map.of("region","west"),null,null,TrustLevel.OFFICIAL),"pricing");
    }

    private final IndexedChunk caption = row(3,"下表价格包含税费。");
    private final IndexedChunk first = row(7,"项目: 甲; 费用: 40 元");
    private final IndexedChunk second = row(8,"项目: 乙; 费用: 80 元");

    @Test void rowKeepsItsOwnValuesAndConditionSource() {
        var source = new TableContext(List.of(caption,first));
        assertThat(source.enrich(first).text()).contains("包含税费","40 元");
        assertThat(source.enrich(second).text()).contains("包含税费","80 元","L3").doesNotContain("40 元");
        assertThat(source.enrich(second).sourceAnchor()).isEqualTo(second.hit().sourceAnchor());
        assertThat(TableContext.anchors(List.of(second))).contains(caption.hit().sourceAnchor());
    }

    @Test void neverCrossBoundariesOrBorrowUnrelatedMaterial() {
        for (var other : List.of(row(3,"上一季度包含税费。"),new IndexedChunk(caption.hit(),"staff"),
                new IndexedChunk(new EvidenceHit("doc:3",2,"费用#L3-L3",caption.hit().text(),
                        caption.hit().dimensions(),null,null,TrustLevel.OFFICIAL),"pricing"),
                new IndexedChunk(new EvidenceHit("other:3",1,"费用#L3-L3",caption.hit().text(),
                        caption.hit().dimensions(),null,null,TrustLevel.OFFICIAL),"pricing"))) {
            assertThat(new TableContext(List.of(other,first)).enrich(second)).isEqualTo(second.hit());
        }
        assertThat(new TableContext(List.of(caption,row(5,"正文"))).enrich(first)).isEqualTo(first.hit());
        assertThat(new TableContext(List.of(caption)).enrich(second)).isEqualTo(second.hit());
        assertThat(new TableContext(List.of(caption,caption)).enrich(first)).isEqualTo(first.hit());
    }
}
