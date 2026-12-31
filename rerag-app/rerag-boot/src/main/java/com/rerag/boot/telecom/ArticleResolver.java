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
                        RefusalReason refusal, String ranking, int supplemented, String interpretation,
                        List<EvidenceHit> rankedHits) {
        private Proof(String subject, List<EvidenceHit> candidates, List<Article> claims,
                      RefusalReason refusal, String ranking, int supplemented, String interpretation) {
            this(subject,candidates,claims,refusal,ranking,supplemented,interpretation,candidates);
        }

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
        boolean unavailable=reason==RefusalReason.REFLECTION_UNAVAILABLE;
        return new ReasoningResult(ReasoningOutcome.REFUSED,reason,null,1,List.of(),List.of(),List.of(),
                null,null,unavailable,unavailable?"REFLECTION_UNAVAILABLE":null);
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

    public Optional<Proof> resolve(ElasticsearchEvidenceIndex index, ReasoningRequest request,
                                   IntentCoverage interpreter, boolean advanced) {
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
        return Optional.of(select(query,subject,articles,initial,interpreter,advanced));
    }

    private static Proof stop(String subject,RefusalReason why) {
        return new Proof(subject,List.of(),List.of(),why,"SKIP",0,"SCOPE");
    }

    Proof select(EvidenceQuery query,String subject,List<Article> all,List<EvidenceHit> initial) {
        return select(query,subject,all,initial,null,false);
    }

    Proof select(EvidenceQuery query,String subject,List<Article> all,List<EvidenceHit> initial,
                 IntentCoverage interpreter, boolean advanced) {
        String q = query.request().question().replace(subject,"");
        if (vocabulary.unsupported(q)) return stop(subject,RefusalReason.NO_EVIDENCE);
        var fields=new LinkedHashSet<String>();
        for (Article item:all) if (vocabulary.asksFor(q,item.field())) fields.add(item.field());
        String decision="LITERAL";
        boolean semantic=interpreter!=null && !vocabulary.explicitRequest(query.request().question(),subject,fields);
        if (semantic) {
            var plan=interpreter.resolve(query.request().question(),all);
            decision="SEMANTIC_"+plan.state();
            if (plan.state()!=IntentCoverage.State.MATCHED) {
                var why=plan.state()==IntentCoverage.State.UNAVAILABLE
                        ? RefusalReason.REFLECTION_UNAVAILABLE : RefusalReason.NO_EVIDENCE;
                return new Proof(subject,List.of(),List.of(),why,"SKIP",0,decision);
            }
            // Preserve explicit fields even when a model focuses on just one of the sub-questions.
            fields.addAll(plan.fields());
        }
        Map<String,Article> needed = new LinkedHashMap<>();
        for (var item : all) {
            if (!fields.contains(item.field())) continue;
            Article previous = needed.putIfAbsent(item.field(),item);
            if (previous!=null && !previous.value().equals(item.value()))
                return stop(subject,RefusalReason.CONFLICT);
        }
        if (needed.isEmpty() || vocabulary.missingKnownField(q,needed.keySet(),semantic ? all : List.of()))
            return new Proof(subject,List.of(),List.of(),RefusalReason.NO_EVIDENCE,"SKIP",0,"UNRESOLVED_FIELD");
        if (needed.size()>6 || needed.values().stream().anyMatch(a -> a.field().isBlank()
                || a.value().codePoints().noneMatch(Character::isLetterOrDigit)
                || a.value().matches("(?s).*[「」\\[\\]].*")))
            return stop(subject,RefusalReason.CONFLICT);
        var authorized = all.stream().map(Article::source).toList();
        var pool = initial.stream().filter(authorized::contains).limit(10).toList();
        // Rank first, then repair gaps only from the independently scoped same-subject query.
        if (advanced) return new Proof(subject,pool,List.copyOf(needed.values()),null,"DYNAMIC",0,decision);
        var claims = List.copyOf(needed.values());
        // A complete literal lookup has no ranking decision left. Do not bypass experiments,
        // missing candidates or a semantically interpreted request.
        if (!semantic && interpreter!=null && selector.canUseDirectLookup()
                && claims.stream().allMatch(c -> pool.contains(c.source())))
            return new Proof(subject,pool,claims,null,"DIRECT",0,decision);
        var top = selector.select(query,pool,3);
        int missing = (int)claims.stream().filter(a -> !top.hits().contains(a.source())).count();
        return new Proof(subject,pool,claims,null,top.mode(),missing,decision,List.copyOf(top.hits()));
    }
}
