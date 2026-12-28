package com.rerag.boot.governance;

import static org.junit.jupiter.api.Assertions.*;

import com.rerag.boot.governance.AgentCatalog.*;
import com.rerag.service.reasoning.ExperimentPolicy.Expansion;
import com.rerag.service.reasoning.ExperimentPolicy.Strategy;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class AgentCatalogTest {
    private static final Set<String> ALLOWED = Set.of("demo");
    private static final Model MODEL = new Model("回答", "demo", 0.2, 1024);
    private static final Template TEMPLATE = new Template("教学", "{{agent}} 面向 {{audience}}");
    private static final Agent AGENT = new Agent("讲师", "初学者", "fast@1", "style@1",
            Strategy.RERAG, Expansion.NONE, Backend.ELASTICSEARCH);
    private static final Check OK = new Check(true, "demo", 50, Instant.EPOCH);

    private AgentCatalog draft() {
        return AgentCatalog.empty().addModel("fast", MODEL, ALLOWED).next()
                .addPrompt("style", TEMPLATE).next().addAgent("tutor", AGENT).next();
    }

    @Test void draftAndFailedChecksCannotBePublishedOrExecuted() {
        var pending = draft();
        assertThrows(ResponseStatusException.class, () -> pending.resolve("tutor@1", ALLOWED));
        assertThrows(ResponseStatusException.class, () -> pending.publish("tutor@1", ALLOWED));
        var failed = pending.checked("fast@1", new Check(false, "", 42, Instant.EPOCH)).next();
        assertThrows(ResponseStatusException.class, () -> failed.publish("tutor@1", ALLOWED));
    }

    @Test void publishingSwitchesOnlyOnePointerAndSnapshotsSurviveRollback() {
        var release = draft().checked("fast@1", OK).next().publish("tutor@1", ALLOWED).next();
        var updated = release.addPrompt("style", new Template("短答", "简洁")).next()
                .addModel("fast", new Model("新配置", "demo", 0.7, 2048), ALLOWED).next()
                .addAgent("tutor", new Agent("讲师", "初学者", "fast@1", "style@2",
                        Strategy.ADVANCED, Expansion.HYDE, Backend.MILVUS)).next();
        assertEquals("讲师 面向 初学者", updated.resolve("tutor@1", ALLOWED).instruction());
        assertEquals(MODEL, updated.resolve("tutor@1", ALLOWED).model());
        var second = updated.publish("tutor@2", ALLOWED).next();
        assertThrows(ResponseStatusException.class, () -> second.resolve("tutor@1", ALLOWED));
        assertThrows(ResponseStatusException.class, () -> second.withdraw("tutor@1"));
        assertEquals("简洁", second.resolve("tutor@2", ALLOWED).instruction());
        var rollback = second.publish("tutor@1", ALLOWED).next();
        assertEquals(release.resolve("tutor@1", ALLOWED), rollback.resolve("tutor@1", ALLOWED));
        assertTrue(rollback.withdraw("tutor@1").next().active().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> rollback.active().clear());
    }

    @Test void policyRemovalBlocksExistingReleasesAndSnapshotsRoundTrip() {
        var release = draft().checked("fast@1", OK).next().publish("tutor@1", ALLOWED).next();
        var mapper = new ObjectMapper();
        var copy = mapper.readValue(mapper.writeValueAsString(release), AgentCatalog.class);
        assertEquals(release, copy);
        assertThrows(ResponseStatusException.class, () -> copy.resolve("tutor@1", Set.of("different")));
    }

    @Test void unknownModelBrokenRefsAndUnboundedInputsAreRejected() {
        var empty = AgentCatalog.empty();
        assertThrows(ResponseStatusException.class, () -> empty.addModel("other", MODEL, Set.of()));
        assertThrows(ResponseStatusException.class, () -> empty.addModel("a@1", MODEL, ALLOWED));
        assertThrows(ResponseStatusException.class, () -> empty.addModel("a", new Model("A","demo",1.1,512),ALLOWED));
        assertThrows(ResponseStatusException.class, () -> empty.addModel("a", new Model("A","demo",0.1,9000),ALLOWED));
        assertThrows(ResponseStatusException.class, () -> empty.addAgent("tutor", AGENT));
        assertThrows(ResponseStatusException.class, () -> empty.addPrompt("style", new Template("A","{{key}}")));
        assertThrows(ResponseStatusException.class, () -> empty.addPrompt("style", new Template("A","x".repeat(1501))));
    }
}
