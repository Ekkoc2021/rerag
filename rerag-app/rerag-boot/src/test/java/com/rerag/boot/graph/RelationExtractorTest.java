package com.rerag.boot.graph;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class RelationExtractorTest {
    private EvidenceHit hit(String text) {
        return new EvidenceHit("d:1", 1, "p1-L1", text, Map.of(), null, null, TrustLevel.OFFICIAL);
    }

    @Test void structuredFactsDoNotCallModelAndSelfLinksAreExcluded() {
        var service = new RelationExtractor(new ObjectMapper(), p -> { throw new AssertionError(); });
        var result = service.extract(List.of(hit("设备 | 归属 | 仓库\n甲 | 同 | 甲\n设备 | 归属 | 仓库")),
                RelationExtractor.Mode.STRUCTURED);
        assertThat(result.calls()).isZero();
        assertThat(result.links()).hasSize(1);
    }

    @Test void validateEveryLabelAndOriginalQuoteBeforeWriting() {
        var service = new RelationExtractor(new ObjectMapper(), p -> """
            {"facts":[
             {"id":0,"subject":"甲","object":"乙","relation":"属于","quote":"甲属于乙"},
             {"id":0,"subject":"甲","object":"丙","relation":"属于","quote":"甲属于乙"},
             {"id":0,"subject":"甲","object":"乙","relation":"收购","quote":"甲收购乙"},
             {"id":1,"subject":"甲","object":"乙","relation":"属于","quote":"甲属于乙"}]}
            """);
        var result = service.extract(List.of(hit("甲属于乙。")), RelationExtractor.Mode.AUTO);
        assertThat(result.calls()).isOne();
        assertThat(result.rejected()).isEqualTo(3);
        assertThat(result.links()).hasSize(1);
    }

    @Test void invalidExtractionDoesNotReplaceOldGraphWithEmptyOutput() {
        for (var reply : List.of("invalid", "{\"facts\":[]}")) {
            var service = new RelationExtractor(new ObjectMapper(), p -> reply);
            assertThatThrownBy(() -> service.extract(List.of(hit("甲属于乙")), RelationExtractor.Mode.AUTO))
                    .isInstanceOf(ResponseStatusException.class);
        }
    }
}
