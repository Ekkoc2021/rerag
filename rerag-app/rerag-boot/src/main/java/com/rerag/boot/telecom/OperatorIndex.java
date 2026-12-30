package com.rerag.boot.telecom;

import java.util.*;
import java.util.regex.Pattern;
import static com.rerag.boot.telecom.TelecomEncoder.Unavailable;

/** Versioned, bounded in-memory exact search over the public synthetic handbook. No customer data. */
final class OperatorIndex {
    enum Scene { SHOP, FIELD, NETWORK }
    enum Method { RAW, CONTEXT, LATE, MMR, RANDOM, HARD }
    record Page(String id, String title, Scene scene, List<String> body, List<String> context) {}
    record Hit(String id, String title, String quote, double score) {}
    record Ranking(Method method, List<Hit> hits) {}
    record Row(String id, Page page, String text, String context, double[] raw, double[] enhanced, double[] late) {}
    record Candidate(Row row, double relevance, double[] vector) {}

    private static final Pattern TOKENS = Pattern.compile("[a-z0-9]+|[\\p{IsHan}]");
    private final List<Row> rows;
    final String model;
    final PairwiseRanker ranker;

    OperatorIndex(List<Page> pages, TelecomEncoder encoder, PairwiseRanker ranker) {
        this.ranker = ranker;
        var built = new ArrayList<Row>();
        Set<String> ids = new HashSet<>();
        String version = null;
        for (var page : pages) {
            if (!ids.add(page.id()) || page.title().isBlank() || page.scene() == null || page.body().isEmpty()
                    || page.body().size() > 9 || page.context().size() != page.body().size()) {
                throw new IllegalArgumentException("Invalid handbook page");
            }
            // Three representations. Late pooling spans exactly one version of one authorized page.
            var groups = new ArrayList<List<String>>();
            var full = new ArrayList<>(List.of(page.title()));
            full.addAll(page.body());
            groups.add(full);
            for (int i = 0; i < page.body().size(); i++) {
                groups.add(List.of(page.body().get(i)));
                groups.add(List.of(enriched(page, i)));
            }
            var batch = encoder.encode(groups);
            if (version != null && !version.equals(batch.model())) throw new Unavailable();
            version = batch.model();
            var v = batch.vectors();
            for (int i = 0; i < page.body().size(); i++) {
                built.add(new Row(page.id() + "-" + (i + 1), page, page.body().get(i), enriched(page, i),
                        v.get(1 + 2*i).getFirst(), v.get(2 + 2*i).getFirst(), v.getFirst().get(i+1)));
            }
        }
        rows = List.copyOf(built);
        model = Objects.requireNonNull(version);
        if (!model.equals(ranker.model())) throw new Unavailable();
    }

    private static String enriched(Page page, int i) {
        return page.title() + " " + page.context().get(i) + " " + page.body().get(i);
    }

    static double dot(double[] a, double[] b) {
        if (a.length != b.length) throw new Unavailable();
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += a[i] * b[i];
        return sum;
    }

    static Set<String> tokens(String text) {
        var terms = new HashSet<String>();
        TOKENS.matcher(text.toLowerCase(Locale.ROOT)).results().forEach(m -> terms.add(m.group()));
        return terms;
    }

    static double coverage(Set<String> query, String value) {
        var present = tokens(value);
        return (double) query.stream().filter(present::contains).count() / Math.max(1, query.size());
    }

    Ranking rank(Scene scene, String question, double[] query, Method method, int limit) {
        var terms = tokens(question);
        var candidates = new ArrayList<Candidate>();
        for (var row : rows) {
            if (row.page().scene() != scene) continue;
            var vector = switch (method) {
                case RAW -> row.raw();
                case CONTEXT -> row.enhanced();
                case LATE, MMR, RANDOM, HARD -> row.late();
            };
            String lexical = method == Method.RAW ? row.text() : row.context();
            double score = method == Method.HARD || method == Method.RANDOM
                    ? ranker.score(method, terms, query, row)
                    : .55 * dot(query, vector) + .45 * coverage(terms, lexical);
            candidates.add(new Candidate(row, score, vector));
        }
        var chosen = pick(candidates, limit, method == Method.MMR ? .82 : 1);
        return new Ranking(method, chosen.stream().map(c -> new Hit(c.row().id(), c.row().page().title(),
                c.row().text(), c.relevance())).toList());
    }

    /** Keep original relevance for inspection. MMR changes order, not source text. Stable ties follow release order. */
    static List<Candidate> pick(List<Candidate> pool, int limit, double lambda) {
        var left = new ArrayList<>(pool);
        var picked = new ArrayList<Candidate>();
        while (!left.isEmpty() && picked.size() < limit) {
            var best = Collections.max(left, Comparator.comparingDouble(c -> {
                double similarity = lambda == 1 ? 0 : picked.stream().mapToDouble(
                        prior -> dot(c.vector(), prior.vector())).max().orElse(0);
                return lambda * c.relevance() - (1 - lambda) * similarity;
            }));
            picked.add(best);
            left.remove(best);
        }
        return List.copyOf(picked);
    }
}
