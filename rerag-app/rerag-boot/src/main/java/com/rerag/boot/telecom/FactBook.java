package com.rerag.boot.telecom;

import java.text.Normalizer;
import java.util.*;
import static com.rerag.boot.telecom.OperatorIndex.*;

/** A curated schema bound to a released handbook. Neither user text nor the LLM may set slot membership. */
final class FactBook {
    record Scope(String page, List<String> aliases) {}
    record Field(String label, List<String> aliases) {}
    record Topic(String object, List<Scope> scopes, List<Field> fields) {}
    record Claim(String field, String source, String quote) {}
    record Plan(String outcome, String subject, List<Claim> expected) {}
    record Decision(String outcome, String subject, List<String> required, List<String> supplemental,
                    List<Claim> claims, String review) {}

    private final Map<String,Page> pages = new LinkedHashMap<>();
    private final List<Topic> topics;

    FactBook(List<Page> release, List<Topic> topics) {
        this.topics = List.copyOf(topics);
        for (var page : release) {
            if (pages.putIfAbsent(page.id(), page) != null) throw new IllegalArgumentException("Duplicate page");
        }
        var tagged = new HashSet<String>();
        for (var topic : topics) {
            for (var scope : topic.scopes()) {
                Page page = pages.get(scope.page());
                if (page == null || !tagged.add(page.id()) || !page.title().contains(topic.object())
                        || !matches(page.title(), scope.aliases()) || page.body().size()!=topic.fields().size()
                        || topic.fields().stream().map(Field::label).distinct().count()!=topic.fields().size())
                    throw new IllegalArgumentException("Stale fact schema");
            }
        }
        if (!tagged.equals(pages.keySet())) throw new IllegalArgumentException("Missing fact schema");
    }

    private static boolean matches(String value, List<String> aliases) {
        return aliases.stream().anyMatch(value::contains);
    }

    private static Plan stop(String reason) { return new Plan(reason, "", List.of()); }

    static boolean requestsStatus(String question) {
        return matches(question, List.of("工单","订单","进度","状态","到哪了","是否已","生效了吗","修好了吗","销障了吗","预约了吗"));
    }

    Plan plan(Scene scene, String question) {
        String text = Normalizer.normalize(question, Normalizer.Form.NFKC).strip().toUpperCase(Locale.ROOT);
        if (matches(text, List.of("赔偿","补偿","退款","投诉","违约","折扣","密码","身份证号","几点到")))
            return stop("NOT_SUPPORTED");
        var objects = topics.stream().filter(t -> text.contains(t.object())).toList();
        if (objects.size()!=1) return stop("CLARIFY_OBJECT");
        var topic = objects.getFirst();
        var scopes = topic.scopes().stream().filter(s -> matches(text,s.aliases())).toList();
        if (scopes.size()!=1) return stop("CLARIFY_SCOPE");
        var page = pages.get(scopes.getFirst().page());
        if (page.scene()!=scene) return stop("WRONG_SCENE");

        List<Claim> required = new ArrayList<>();
        for (int i=0; i<topic.fields().size(); i++) {
            var field = topic.fields().get(i);
            if (matches(text,field.aliases())) {
                required.add(new Claim(field.label(), page.id()+"-"+(i+1), page.body().get(i)));
            }
        }
        if (required.isEmpty() && requestsStatus(text)) return new Plan("STATUS_ONLY",page.title(),List.of());
        return required.isEmpty() ? stop("NO_EVIDENCE") : new Plan("READY", page.title(), List.copyOf(required));
    }

    /** Exact, slot-specific supplement inside the unique applicable page. The original top K is never rewritten. */
    Decision answer(Plan plan, Ranking candidates) {
        if (!plan.outcome().equals("READY")) return decide(plan,List.of(),List.of(),"SKIPPED");
        var missing = new ArrayList<String>();
        var draft = new ArrayList<Claim>();
        for (var claim : plan.expected()) {
            var hit = candidates.hits().stream().filter(h -> h.id().equals(claim.source())).findFirst();
            if (hit.isEmpty()) {
                missing.add(claim.source());
                draft.add(claim);
            } else {
                if (!plan.subject().equals(hit.get().title())) return deny(plan, "WRONG_SOURCE", "SKIPPED");
                draft.add(new Claim(claim.field(),hit.get().id(),hit.get().quote()));
            }
        }
        return decide(plan,draft,missing,"RULES");
    }

    Decision decide(Plan plan, List<Claim> draft, List<String> missing, String review) {
        if (!plan.outcome().equals("READY")) return deny(plan,plan.outcome(),"SKIPPED");
        var byField = new HashMap<String,Claim>();
        for (Claim actual : draft) {
            if (actual == null || actual.field()==null || byField.putIfAbsent(actual.field(), actual)!=null)
                return deny(plan,"DUPLICATE",review);
        }
        for (var expected : plan.expected()) {
            var actual = byField.remove(expected.field());
            if (actual == null) return deny(plan,"INCOMPLETE",review);
            if (!expected.source().equals(actual.source())) return deny(plan,"WRONG_SOURCE",review);
            // Permit display whitespace at the edges, never drop numeric units, negation or qualifiers.
            if (actual.quote()==null || !expected.quote().strip().equals(actual.quote().strip()))
                return deny(plan,"UNSUPPORTED_CLAIM",review);
        }
        if (!byField.isEmpty()) return deny(plan,"EXTRA_CLAIM",review);
        return new Decision("VERIFIED",plan.subject(),labels(plan),List.copyOf(missing),plan.expected(),review);
    }

    static Decision deny(Plan plan, String reason, String review) {
        return new Decision(reason, plan.subject(), labels(plan), List.of(), List.of(), review);
    }

    private static List<String> labels(Plan plan) {
        return plan.expected().stream().map(Claim::field).toList();
    }
}
