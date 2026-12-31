package com.rerag.boot.telecom;

import com.rerag.boot.quality.RankRegistry;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.Rankings;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * A second stage over already authorized ES candidates. The private CPU worker never gets
 * material from other spaces, and its scores are not mixed with ES vector distances.
 */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.url")
public final class EvidenceSelection {
    public enum Mode { BASE, CONTEXT, LATE, MMR, COVERAGE }
    public record Candidate(EvidenceHit hit, double[] vector, double relevance, String required) {}
    public record Selection(List<EvidenceHit> hits, String mode) {}
    private static final int WIDTH = 10;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private RankRegistry registry;
    private final TelecomEncoder encoder;
    private final Mode mode;
    private final Semaphore slots = new Semaphore(3);

    public EvidenceSelection(ObjectMapper json, @Value("${rerag.telecom.url}") String url,
                             @Value("${lab.telecom.key}") String key,
                             @Value("${rerag.evidence.mode:COVERAGE}") Mode mode) {
        this.encoder = new TelecomEncoder(json,url,key);
        this.mode = mode;
    }

    private RankRegistry.Arm ranker() {
        return registry==null || mode!=Mode.COVERAGE ? RankRegistry.OFF : registry.current();
    }

    boolean canUseDirectLookup() {
        return mode==Mode.COVERAGE && !ranker().enabled();
    }

    public String revision() { return "selection-v2/" + mode + "/" + ranker().key(); }
    public boolean enabled(EvidenceQuery q) { return mode!=Mode.BASE && q.useHeadings(); }

    public Rankings search(ElasticsearchEvidenceIndex index, EvidenceQuery query) {
        if (!enabled(query)) return index.compare(query);
        var r = query.request();
        int k = r.limit();
        if (k>WIDTH) return index.compare(query);
        var pool = new EvidenceQuery(new EvidenceQuery.Request(r.question(),r.dimensions(),r.asOf(),WIDTH),
                query.grantedSpaces(),query.documentId());
        Rankings initial = index.compare(pool);
        Selection selected = select(query,initial.ranked(),k);
        return new Rankings(first(initial.lexical(),k),first(initial.dense(),k),first(initial.fused(),k),
                selected.hits(),initial.vectorAvailable(),initial.rerankStatus()+"/"+selected.mode());
    }

    private static List<EvidenceHit> first(List<EvidenceHit> hits, int k) {
        return List.copyOf(hits.subList(0,Math.min(k,hits.size())));
    }

    public Selection select(EvidenceQuery query, List<EvidenceHit> hits, int limit) {
        Selection baseline = new Selection(first(hits,limit),"BASE");
        if (!enabled(query) || hits.size()<2 || hits.size()>WIDTH) return baseline;
        if (!slots.tryAcquire()) return new Selection(baseline.hits(),"BUSY");
        try {
            return encode(query.request().question(),hits,limit);
        } catch (TelecomEncoder.Unavailable failure) {
            return new Selection(baseline.hits(),"ENCODER_UNAVAILABLE");
        } finally {
            slots.release();
        }
    }

    private static String clipped(String text,int max) {
        return text.substring(0,text.offsetByCodePoints(0,Math.min(max,text.codePointCount(0,text.length()))));
    }

    private static String family(EvidenceHit hit) {
        return hit.chunkId().split(":",2)[0]+"@"+hit.documentVersion();
    }

    private Selection encode(String question,List<EvidenceHit> hits,int limit) {
        // Group short pieces by document and version before attention, never across versions.
        Map<String,List<Integer>> groups = new LinkedHashMap<>();
        List<String> sections = new ArrayList<>();
        for (int i=0; i<hits.size(); i++) {
            EvidenceHit hit = hits.get(i);
            String context = Article.from(hit).map(Article::key).orElse(hit.sourceAnchor());
            sections.add(clipped(context,40)+" "+clipped(hit.text(),94));
            String group = mode==Mode.CONTEXT ? "single"+i : family(hit);
            groups.computeIfAbsent(group, ignored->new ArrayList<>()).add(i);
        }
        List<List<Integer>> windows = new ArrayList<>();
        List<List<String>> batches = new ArrayList<>();
        batches.add(List.of(clipped(question,320)));
        for (var group : groups.values()) {
            for (int i=0; i<group.size(); i+=3) {
                var ids = group.subList(i,Math.min(i+3,group.size()));
                windows.add(ids);
                batches.add(ids.stream().map(sections::get).toList());
            }
        }
        var vectors = encoder.encode(batches).vectors();
        double[] q = vectors.getFirst().getFirst();
        var pool = new ArrayList<Candidate>();
        for (int i=0; i<windows.size(); i++) {
            var ids = windows.get(i);
            for (int j=0; j<ids.size(); j++) {
                int rank = ids.get(j);
                var hit = hits.get(rank);
                var vector = vectors.get(i+1).get(j);
                var fact = Article.from(hit).filter(a -> question.contains(a.subject()));
                String required = fact.filter(a -> question.contains(a.field())).map(Article::key).orElse("");
                double score = .55/(rank+1) + .45*OperatorIndex.dot(q,vector)
                        + (fact.isPresent() ? .35 : 0) + (required.isEmpty() ? 0 : .30);
                pool.add(new Candidate(hit,vector,score,required));
            }
        }
        var base=pick(pool,limit,mode);
        var arm=ranker();
        if (!arm.enabled()) return new Selection(base,mode.name());
        var adjusted=pool.stream().map(c -> new Candidate(c.hit(),c.vector(),
                c.relevance()+arm.adjustment(question,c.hit().text()),c.required())).toList();
        var alternative=pick(adjusted,limit,mode);
        boolean changed=!alternative.equals(base);
        registry.observe(arm,changed);
        return new Selection(arm.active()?alternative:base,
                mode.name()+"_"+arm.name()+(changed?"_CHANGED":"_SAME"));
    }

    static List<EvidenceHit> pick(List<Candidate> input, int limit, Mode mode) {
        var remaining = new ArrayList<>(input);
        var chosen = new ArrayList<Candidate>();
        var covered = new HashSet<String>();
        while (!remaining.isEmpty() && chosen.size()<limit) {
            // A new required field has priority over another example of an already covered field.
            var next = Collections.max(remaining,Comparator
                    .comparing((Candidate c) -> mode==Mode.COVERAGE && !c.required().isEmpty()
                            && !covered.contains(c.required()))
                    .thenComparingDouble(c -> {
                        if (mode!=Mode.MMR && mode!=Mode.COVERAGE) return c.relevance();
                        double overlap = chosen.stream().mapToDouble(p -> OperatorIndex.dot(p.vector(),c.vector()))
                                .max().orElse(0);
                        return .82*c.relevance()-.18*overlap;
                    }));
            covered.add(next.required());
            chosen.add(next);
            remaining.remove(next);
        }
        return chosen.stream().map(Candidate::hit).toList();
    }
}
