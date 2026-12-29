package com.rerag.boot.graph;

import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.graph.KnowledgeGraph;
import com.rerag.service.graph.KnowledgeGraph.Edge;
import com.rerag.service.reasoning.GraphGuidance;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.Rankings;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@Profile("lab")
public final class GraphRetrieval {
    public record Search(long revision, long epoch, KnowledgeGraph.View graph, List<EvidenceHit> evidence) {}
    private final ElasticsearchEvidenceIndex index;
    private final GraphProjection store;
    private final KnowledgeEpoch epoch;

    public GraphRetrieval(GraphProjection store, KnowledgeEpoch epoch, ElasticsearchProperties config,
                          EmbeddingProvider embeddings, ObjectProvider<Reranker> reranker) {
        this.store = store;
        this.epoch = epoch;
        this.index = new ElasticsearchEvidenceIndex(config, embeddings, reranker.getIfAvailable());
    }

    public long revision() { return store.revision(); }

    List<EvidenceHit> document(String space, String document, long version) {
        var hits = index.graphDocument(space, document, 256);
        if (hits.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (hits.size() > 256) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        if (hits.stream().anyMatch(hit -> hit.documentVersion() != version)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Document version changed");
        }
        return hits;
    }

    Search inspect(EvidenceQuery query, boolean global, int hops, List<String> seeds) {
        long generation = epoch.current();
        long revision = revision();
        var rows = store.read(query.grantedSpaces(), query.documentId());
        var ids = rows.stream().flatMap(row -> row.links().stream()).map(RelationExtractor.Link::chunk)
                .distinct().toList();
        // Never construct topology from stale, inaccessible or inapplicable edges, even as bridges.
        Map<String, EvidenceHit> visible = new LinkedHashMap<>();
        for (int offset = 0; offset < ids.size(); offset += 200) {
            var page = ids.subList(offset, Math.min(offset + 200, ids.size()));
            for (var hit : index.graphSources(query, page)) visible.put(hit.chunkId(), hit);
        }
        List<Edge> edges = new ArrayList<>();
        for (var row : rows) {
            for (var link : row.links()) {
                var hit = visible.get(link.chunk());
                if (hit != null && hit.documentVersion() == row.version() && link.fact().groundedIn(hit.text())) {
                    edges.add(new Edge(link.fact(), link.chunk(), row.version(), hit.sourceAnchor()));
                }
            }
        }
        if (epoch.current() != generation || revision != revision()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Knowledge or graph changed");
        }
        var view = new KnowledgeGraph(edges).search(query.request().question(), seeds, global, hops,
                query.request().limit());
        return new Search(revision, generation, view, view.selected().stream().map(visible::get).toList());
    }

    Search preview(EvidenceQuery query, boolean global, int hops) {
        var initial = inspect(query, global, hops, List.of());
        if (global || initial.graph().nodes() == 0 || !initial.graph().seeds().isEmpty()) return initial;
        var seeds = index.compare(query).ranked().stream().map(EvidenceHit::chunkId).toList();
        return inspect(query, false, hops, seeds);
    }

    /** Keep ordinary retrieval as a backstop, including documents not yet projected. */
    public Rankings rank(EvidenceQuery query, boolean global, GraphGuidance guidance) {
        long before = epoch.current();
        var base = index.compare(query);
        var result = inspect(query, global, 3, base.ranked().stream().map(EvidenceHit::chunkId).toList());
        if (before != result.epoch()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var ordered = new LinkedHashMap<String,EvidenceHit>();
        // Reserve a slot for a top textual match outside the projection (often a scanned sheet).
        if (!base.ranked().isEmpty() && query.request().limit() > 1) {
            var best = base.ranked().getFirst();
            if (!result.graph().selected().contains(best.chunkId())) ordered.put(best.chunkId(), best);
        }
        result.evidence().forEach(h -> ordered.put(h.chunkId(), h));
        base.ranked().forEach(h -> ordered.putIfAbsent(h.chunkId(), h));
        var selected = ordered.values().stream().limit(query.request().limit()).toList();
        guidance.include(result.graph(), global, selected);
        String mode = result.evidence().isEmpty() ? "GRAPH_EMPTY" : global ? "GRAPH_GLOBAL" : "GRAPH_LOCAL";
        return new Rankings(base.lexical(), base.dense(), base.fused(), selected, base.vectorAvailable(),
                mode + "/" + base.rerankStatus());
    }
}
