package com.rerag.boot.telecom;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static com.rerag.boot.telecom.OperatorIndex.*;

class TelecomRankTest {
    @Test void releaseBindsWeightsToExactDocuments() throws Exception {
        var release = new ObjectMapper().readValue(
                new ClassPathResource("telecom/ranker.json").getContentAsByteArray(), PairwiseRanker.class);
        byte[] pages = new ClassPathResource("telecom/pages.json").getContentAsByteArray();
        release.validate(pages);
        pages[0]++;
        assertThrows(IllegalArgumentException.class, () -> release.validate(pages));
    }

    @Test void usesCorrectFeatureOrderAndRejectsDimensionDrift() {
        double[] v = {1};
        var row = new Row("1", new Page("A","办理",Scene.SHOP,List.of("月租"),List.of("渠道")),
                "月租","渠道", v, v, v);
        var model = new PairwiseRanker("model","test","",new double[6],new double[]{1,2,4,8,16,.5});
        assertEquals(1+2+4+4, model.score(Method.HARD,Set.of("办"), v,row));
        assertEquals(0, model.score(Method.RANDOM,Set.of("办"),v,row));
        assertThrows(TelecomEncoder.Unavailable.class, () -> model.score(Method.HARD,Set.of(),new double[2],row));
    }
}
