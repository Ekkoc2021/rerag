package com.rerag.service.reasoning;

import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.Rankings;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.rerag.service.reasoning.ExperimentPolicy.*;

class ExperimentPolicyTest {
    private final Instant now = Instant.parse("2026-06-01T00:00:00Z");
    private final EvidenceQuery.Request q = new EvidenceQuery.Request("test",Map.of("area","west"),now,5);

    private EvidenceHit hit(String id) {
        return new EvidenceHit(id,1,"L1",id,q.dimensions(),null,null,TrustLevel.OFFICIAL);
    }

    private Rankings ranks(String key) {
        List<EvidenceHit> hits = List.of(hit(key));
        return new Rankings(hits,hits,hits,hits,true,"OK");
    }

    @Test void approvalIsVersionBoundAndDoesNotSuppressExplicitConflict() {
        var pair = List.of(hit("catalog:a"),hit("catalog:b"));
        var plain = new RequestScope(q.dimensions(),now,Set.of("west"));
        var prior = new RequestScope(q.dimensions(),Set.of("area"),now,Set.of("west"),Set.of("catalog@2"));
        var active = new RequestScope(q.dimensions(),Set.of("area"),now,Set.of("west"),Set.of("catalog@1"));
        assertTrue(ConflictDetector.findConflict(pair,plain).isPresent());
        assertTrue(ConflictDetector.findConflict(pair,prior).isPresent());
        assertTrue(ConflictDetector.findConflict(pair,active).isEmpty());
        assertTrue(ConflictDetector.isConflictPair(pair.getFirst(),pair.getLast()));
    }

    @Test void fanOutCannotInventSpacesOrChangeTime() {
        var spaces = Set.of("a","b");
        var policy = new ExperimentPolicy(Strategy.AGENTIC,Expansion.MULTI_QUERY,query -> {
            assertTrue(spaces.containsAll(query.grantedSpaces()));
            assertEquals(now,query.request().asOf());
            assertEquals(q.dimensions(),query.request().dimensions());
            return ranks(query.grantedSpaces().size()==1 ? query.grantedSpaces().iterator().next():"rewrite");
        },prompt -> "other\nother\nother");
        assertEquals(3, policy.retrieve(new EvidenceQuery(q,spaces)).size());
        assertEquals(3, policy.decisions().size());
        assertTrue(policy.retrieve(new EvidenceQuery(q,spaces)).isEmpty());
    }

    @Test void boundedCallsAndEmptyGrants() {
        var count = new AtomicInteger();
        var p = new ExperimentPolicy(Strategy.AGENTIC,Expansion.NONE,query -> {
            count.incrementAndGet();
            return ranks("result");
        },q -> fail());
        assertTrue(p.retrieve(new EvidenceQuery(q,Set.of())).isEmpty());
        assertEquals(0,count.get());
        assertTrue(p.retrieve(new EvidenceQuery(q,Set.of("a","b","c","d","e","f","g"))).isEmpty());
        assertEquals(6,count.get());
    }

    @Test void missingVectorIsNotScoredAsDense() {
        var p = new ExperimentPolicy(Strategy.NAIVE,Expansion.NONE,
                query -> new Rankings(List.of(hit("one")),List.of(),List.of(),List.of(),false,"EMPTY"),q->fail());
        assertThrows(IllegalStateException.class,()->p.retrieve(new EvidenceQuery(q,Set.of("a"))));
    }

    @Test void expansionFailureRetainsOriginalHits() {
        var p = new ExperimentPolicy(Strategy.ADVANCED,Expansion.HYDE,query->ranks("ok"),
                prompt->{ throw new IllegalArgumentException(); });
        assertEquals(List.of(hit("ok")),p.retrieve(new EvidenceQuery(q,Set.of("a"))));
        assertEquals("EXPANSION_FAILED",p.decisions().getLast().action());
    }
}
