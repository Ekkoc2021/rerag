package com.rerag.boot.telecom;

import com.rerag.service.reasoning.*;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Extractive proof for the explicitly approved multi-topic document format.
 * All lookup operations go through the live ES scope. No uploaded questions, gold IDs or fixed page map.
 */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.url")
public final class ArticleResolver {
    public record Proof(String subject, List<EvidenceHit> candidates, List<Article> claims,
                        RefusalReason refusal, String ranking, int supplemented) {
        public ReasoningResult result() {
            if (refusal!=null) return refused(refusal);
            var facts = claims.stream().map(Article::source).distinct()
                    .sorted(Comparator.comparing(h -> h.chunkId()+"@"+h.documentVersion())).toList();
            if (facts.isEmpty()) return refused(RefusalReason.NO_EVIDENCE);
            var text = new StringJoiner("\n");
            for (Article claim : claims) {
                // Never copy from a model output. Verify the complete span and source again on publication.
                if (!subject.equals(claim.subject()) || !Article.from(claim.source()).orElseThrow().equals(claim)
                        || claim.value().matches("(?s).*\\[[eE]?[0-9]+].*"))
                    return refused(RefusalReason.CONFLICT);
                text.add(claim.field()+" · "+claim.value()+" [e"+(facts.indexOf(claim.source())+1)+"]");
            }
            return new ReasoningResult(ReasoningOutcome.ANSWER_READY,null,null,supplemented>0?2:1,
                    List.of(),List.of(new Assessment.Sufficient(facts)),facts,text.toString(),null,false,null);
        }
    }

    public static ReasoningResult refused(RefusalReason reason) {
        return new ReasoningResult(ReasoningOutcome.REFUSED,reason,null,1,List.of(),List.of(),List.of(),
                null,null,false,null);
    }

    private final EvidenceSelection selector;
    private final FieldVocabulary vocabulary;

    public ArticleResolver(EvidenceSelection selector) throws java.io.IOException {
        this.selector = selector;
        this.vocabulary = new FieldVocabulary(new ClassPathResource("telecom/fields.txt")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static boolean registered(EvidenceHit hit, RequestScope scope) {
        return scope.multiTopicVersions().contains(hit.chunkId().split(":",2)[0]+"@"+hit.documentVersion());
    }

    public Optional<Proof> resolve(ElasticsearchEvidenceIndex index,ReasoningRequest request) {
        var scope = request.scope();
        if (scope.multiTopicVersions().isEmpty() || !scope.grantedSpaces().contains("course"))
            return Optional.empty();
        String q = request.question();
        var query = new EvidenceQuery(new EvidenceQuery.Request(q,scope.dimensions(),scope.asOf(),32),
                // Restrict even multi-space administrators to the approved course corpus.
                Set.of("course"));
        var initial = index.articles(query,null);
        var subjects = initial.stream().filter(h -> registered(h,scope)).map(Article::from)
                .flatMap(Optional::stream).map(Article::subject).filter(q::contains).distinct().toList();
        if (subjects.isEmpty()) return Optional.empty();
        if (subjects.size()!=1) return Optional.of(stop("",RefusalReason.CONFLICT));
        String subject = subjects.getFirst();
        var matched = index.articles(query,subject);
        if (matched.size()>32) return Optional.of(stop(subject,RefusalReason.CONFLICT));
        var articles = matched.stream().map(Article::from).flatMap(Optional::stream)
                .filter(a -> a.subject().equals(subject)).toList();
        if (articles.isEmpty() || articles.stream().anyMatch(a -> !registered(a.source(),scope)))
            return Optional.of(stop(subject,RefusalReason.NO_EVIDENCE));
        return Optional.of(select(query,subject,articles,initial));
    }

    private static Proof stop(String subject,RefusalReason why) {
        return new Proof(subject,List.of(),List.of(),why,"SKIP",0);
    }

    Proof select(EvidenceQuery query,String subject,List<Article> all,List<EvidenceHit> initial) {
        String q = query.request().question().replace(subject,"");
        if (vocabulary.unsupported(q)) return stop(subject,RefusalReason.NO_EVIDENCE);
        Map<String,Article> needed = new LinkedHashMap<>();
        for (var item : all) {
            if (!vocabulary.asksFor(q,item.field())) continue;
            Article previous = needed.putIfAbsent(item.field(),item);
            if (previous!=null && !previous.value().equals(item.value()))
                return stop(subject,RefusalReason.CONFLICT);
        }
        if (needed.isEmpty() || vocabulary.missingKnownField(q,needed.keySet()))
            return stop(subject,RefusalReason.NO_EVIDENCE);
        var authorized = all.stream().map(Article::source).toList();
        var pool = initial.stream().filter(authorized::contains).limit(10).toList();
        // Rank first, then repair gaps only from the independently scoped same-subject query.
        var top = selector.select(query,pool,3);
        var claims = List.copyOf(needed.values());
        int missing = (int)claims.stream().filter(a -> !top.hits().contains(a.source())).count();
        return new Proof(subject,pool,claims,null,top.mode(),missing);
    }
}
