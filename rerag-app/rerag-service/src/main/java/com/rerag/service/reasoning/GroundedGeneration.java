package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.TrustLevel;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * A per-request plan over approved, already scoped excerpts. Each intent still passes through
 * the normal graph, dynamic retrieval, real generation and publication checks.
 */
public final class GroundedGeneration implements AnswerGenerator {
    public record Requirement(String field, String value, EvidenceHit source) {
        public Requirement {
            if (field.isBlank() || value.isBlank() || source.trust()!=TrustLevel.OFFICIAL
                    || !source.text().contains(value) || value.matches("(?s).*[「」\\[\\]\\r\\n].*"))
                throw new IllegalArgumentException("Expected a reviewed, contiguous source value");
        }
    }

    private static final Pattern CLAIM=Pattern.compile("([^「」\\[\\]。\\r\\n]*)「([^「」]+)」([^「」\\[\\]。\\r\\n]*)\\[(e[1-9][0-9]*)]。");
    private final LlmAnswerGenerator writer;
    private final Map<EvidenceHit,String> required;

    private final boolean retry;

    private GroundedGeneration(LlmAnswerGenerator writer,List<Requirement> facts,boolean retry) {
        this.retry=retry;
        this.writer=Objects.requireNonNull(writer);
        this.required=new LinkedHashMap<>();
        for (var r:facts) required.put(r.source(),r.value());
        if (facts.isEmpty() || facts.size()>6 || required.size()!=facts.size())
            throw new IllegalArgumentException("Ambiguous evidence set");
    }

    @Override public AnswerDraft generate(String question,List<EvidenceHit> eligible) {
        if (!required.keySet().equals(Set.copyOf(eligible))) return new AnswerDraft.Refused("Incomplete plan");
        return writer.generateQuoted(question,eligible,required,retry);
    }

    /**
     * A literal is exempt from re-parsing only after byte-for-byte matching the entire required
     * value on its own citation. All model-authored words still go through the ordinary verifier.
     * Bounded integer and quota comparisons are local to this source, never pooled.
     */
    AnswerVerifier.Verification verify(String text,List<EvidenceHit> declared,List<EvidenceHit> eligible) {
        return verify(text,declared,eligible,required);
    }

    static AnswerVerifier.Verification verify(String text,List<EvidenceHit> declared,List<EvidenceHit> eligible,
                                               Map<EvidenceHit,String> required) {
        var failed=AnswerVerifier.Verification.failed("citation or literal coverage failed");
        if (!Set.copyOf(eligible).equals(required.keySet()) || !Set.copyOf(declared).equals(required.keySet()))
            return failed;
        var ids=EvidenceNumbering.number(eligible);
        var unused=new HashSet<>(required.keySet());
        var outside=new StringBuilder();
        var matcher=CLAIM.matcher(text);
        int offset=0;
        while (matcher.find()) {
            var hit=ids.get(matcher.group(4));
            if (matcher.start()!=offset || hit==null || !unused.remove(hit)
                    || !matcher.group(2).equals(required.get(hit)) || !hit.text().contains(matcher.group(2)))
                return failed;
            String literal=matcher.group(2);
            String before = GroundedQuantities.mask(matcher.group(1),literal);
            String after = GroundedQuantities.mask(matcher.group(3),literal);
            if (GroundedQuantities.differentPeriod(before,literal) || GroundedQuantities.differentPeriod(after,literal)
                    || GroundedQuantities.unverified(before) || GroundedQuantities.unverified(after))
                return AnswerVerifier.Verification.failed("answer contains a Chinese numeral quantity");
            outside.append(before).append("「原文」").append(after)
                    .append('[').append(matcher.group(4)).append("]。");
            offset=matcher.end();
        }
        if (offset!=text.length() || !unused.isEmpty()) return failed;
        return AnswerVerifier.verify(outside.toString(),declared,eligible,true);
    }

    /** Drop the duplicate copy only when the model already wrote the entire original verbatim. */
    static String render(String verified) {
        return CLAIM.matcher(verified).replaceAll(match -> {
            String lead=match.group(1), quoted=match.group(2);
            String separator="，依据为";
            if (lead.endsWith(separator) && lead.contains(quoted) && match.group(3).isEmpty()) {
                String answer=lead.substring(0,lead.length()-separator.length());
                if (answer.contains(quoted))
                    return java.util.regex.Matcher.quoteReplacement(answer+"["+match.group(4)+"]。");
            }
            return java.util.regex.Matcher.quoteReplacement(match.group());
        });
    }

    public static ReasoningResult answer(ReasoningRequest request, String subject, List<Requirement> facts,
            ExperimentPolicy policy, LlmAnswerGenerator writer, Consumer<String> progress, Consumer<String> step,
            boolean retry) {
        if (!retry) policy.beginGroundedPlan();
        var plan=new ArrayList<SubQuestion>();
        var sources=new LinkedHashMap<EvidenceQuery.Request,EvidenceHit>();
        var scope=request.scope();
        for (var fact:facts) {
            String field=subject+" "+fact.field();
            String document=fact.source().chunkId().split(":",2)[0];
            if (!scope.courseOnly() || !scope.multiTopicVersions().contains(document+"@"+fact.source().documentVersion()))
                throw new IllegalArgumentException("Expected a registered course version");
            var criteria=new EvidenceQuery.Request(field,scope.dimensions(),scope.asOf(),5);
            plan.add(new SubQuestion("p"+(plan.size()+1),field,criteria,document));
            sources.put(criteria,fact.source());
        }
        QueryPlanner planner=(q,s,gaps)->List.copyOf(plan);
        EvidenceAssessor assessor=(sub,hits)->hits.isEmpty()
                ? new Assessment.Unanswerable("No supporting article") : new Assessment.Sufficient(hits);
        var author=new GroundedGeneration(writer,facts,retry);
        var graph=new ReasoningGraph(planner,assessor,query->{
            var expected=sources.get(query.request());
            if (expected==null || !query.acceptsDocument(expected.chunkId())) return List.of();
            if (retry) return List.of(expected); // Same immutable facts, no second ES fan-out.
            var ranked=policy.retrieve(query);
            // Supplement from the authorized second query, never a generated snippet.
            int index=ranked.indexOf(expected);
            step.accept(index<0?"SUPPLEMENT":"RANK_MATCH");
            return List.of(index<0 ? expected : ranked.get(index));
        },author,false,progress);
        return graph.run(request);
    }
}
