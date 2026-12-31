package com.rerag.boot.api;

import com.rerag.boot.governance.AgentCatalog.Backend;
import com.rerag.service.reasoning.ExperimentPolicy.Expansion;
import com.rerag.service.reasoning.ExperimentPolicy.Strategy;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class MainlineReplayTest {
    @Test void sameRequestCannotSilentlyReplayADifferentStrategy() {
        var keys = new HashSet<String>();
        for (var strategy : Strategy.values())
            for (var expansion : Expansion.values())
                for (var backend : Backend.values())
                    assertTrue(keys.add(ManagedPipeline.replayKey(strategy, expansion, backend, null)));
        assertTrue(keys.contains(""));
        assertEquals("telecom@7", ManagedPipeline.replayKey(Strategy.RERAG, Expansion.NONE,
                Backend.ELASTICSEARCH, "telecom@7"));
    }
}
