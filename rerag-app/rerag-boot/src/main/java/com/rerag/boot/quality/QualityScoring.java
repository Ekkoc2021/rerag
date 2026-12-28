package com.rerag.boot.quality;

import com.rerag.boot.quality.Quality.*;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Score only verified outputs. A label never enters the planner or generator. */
public final class QualityScoring {
    private QualityScoring() {}

    private static String document(EvidenceHit hit) {
        return hit.chunkId().split(":", 2)[0];
    }

    /** Alternatives are curated per label and pinned to the same document version. */
    private static String matchKind(Example item, EvidenceHit hit) {
        String key = document(hit);
        if (!item.evidence().containsKey(key) || hit.documentVersion() != item.versions().getOrDefault(key,1L)) {
            return null;
        }
        String text = PromptText.evidenceText(hit.text());
        if (containsLiteral(text, item.evidence().get(key))) return "PRIMARY";
        return item.equivalents().getOrDefault(key, List.of()).stream().anyMatch(p -> containsLiteral(text, p))
                ? "EQUIVALENT" : null;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("\\[e\\d+]", "").replaceAll("\\s+", " ").strip();
    }

    private static boolean contains(String text, String term) {
        return containsLiteral(text, normalize(term));
    }

    // Preserve exact evidence text and case, but never borrow "30 GEL" from "130 GEL".
    private static boolean containsLiteral(String text, String target) {
        if (target.isBlank()) return false;
        String left = Character.isDigit(target.charAt(0)) ? "(?<![0-9.])" : "";
        String right = Character.isDigit(target.charAt(target.length()-1)) ? "(?![0-9]|\\.[0-9])" : "";
        return Pattern.compile(left + Pattern.quote(target) + right).matcher(text).find();
    }

    public static Result evaluate(Example item, String ref, ReasoningResult result, List<EvidenceHit> ranking,
                                  Map<String, Usage> usage, long ms, List<String> steps) {
        var hits = ranking.stream().limit(5).toList();
        var retrieved = new HashSet<String>();
        int rank = 0;
        for (int i = 0; i < hits.size(); i++) {
            if (matchKind(item,hits.get(i)) == null) continue;
            if (rank == 0) rank = i + 1;
            retrieved.add(document(hits.get(i)));
        }
        var missing = new TreeSet<>(item.evidence().keySet());
        var citations = result.citations().stream().map(hit -> {
            String kind = matchKind(item,hit);
            if (kind != null) missing.remove(document(hit));
            return new Citation(hit.chunkId(),hit.documentVersion(),hit.sourceAnchor(),kind != null,kind);
        }).toList();
        String reason = result.refusalReason() == null ? null : result.refusalReason().name();
        String text = normalize(Objects.toString(result.answer(), ""));
        var absent = item.terms().stream().filter(term -> !contains(text, term)).toList();
        boolean correct = item.refuse() == null
                ? result.answer() != null && missing.isEmpty() && absent.isEmpty()
                : result.answer() == null && item.refuse().equals(reason);
        return new Result(item.id(), ref, result.outcome().name(), reason, result.answer(), citations,
                hits.stream().map(EvidenceHit::chunkId).toList(), List.copyOf(missing), absent,
                rank, retrieved.size(), result.degraded(), correct && !result.degraded(), ms, usage, steps, null);
    }

    public static Result error(Example item, String ref, long ms, Map<String, Usage> usage, String code) {
        return new Result(item.id(), ref, "ERROR", code, null, List.of(), List.of(),
                List.copyOf(item.evidence().keySet()), item.terms(), 0, 0, false, false, ms, usage, List.of(), null);
    }

    private static long percentile(long[] times, double fraction) {
        return times[(int) Math.ceil(fraction * times.length) - 1];
    }

    private static <T> int count(Collection<T> rows, Predicate<T> predicate) {
        return (int) rows.stream().filter(predicate).count();
    }

    private static Map<String, Result> select(List<Result> rows, String ref, Set<String> keys) {
        var map = rows.stream().filter(row -> ref.equals(row.ref()))
                .collect(Collectors.toMap(Result::example, row -> row));
        if (!map.keySet().equals(keys)) throw new IllegalStateException("Evaluation incomplete");
        return map;
    }

    static BigDecimal cost(Map<String, Usage> usage, Map<String, Rate> rates) {
        if (usage.isEmpty()) return null;
        BigDecimal total = BigDecimal.ZERO;
        for (var entry : usage.entrySet()) {
            Rate rate = rates.get(entry.getKey());
            Usage u = entry.getValue();
            if (rate == null || u.unknown() > 0) return null;
            total = total.add(rate.input().multiply(BigDecimal.valueOf(u.input())))
                    .add(rate.output().multiply(BigDecimal.valueOf(u.output())));
        }
        return total.movePointLeft(6);
    }

    private static boolean joint(Result row, boolean semantic) {
        return row.passed() && (!semantic || row.judgment() != null && row.judgment().passed());
    }

    private static SemanticStats semanticStats(Collection<Result> rows) {
        var grades = rows.stream().map(Result::judgment).filter(Objects::nonNull).toList();
        int available = count(grades, Judgment::available);
        var times = grades.stream().mapToLong(Judgment::ms).sorted().toArray();
        return new SemanticStats(available, count(grades, Judgment::passed), count(rows, r -> joint(r,true)),
                rows.size() - available, grades.stream().mapToLong(j -> (long) j.input() + j.output()).sum(),
                times.length == 0 ? 0 : percentile(times,.95));
    }

    private static Metrics metrics(Map<String, Result> scored, Map<String, Example> examples,
                                   Map<String, Rate> rates, boolean semantic) {
        var rows = scored.values();
        var positive = rows.stream().filter(r -> examples.get(r.example()).refuse() == null).toList();
        int passed = count(rows, Result::passed);
        int negatives = rows.size() - positive.size();
        int refused = passed - count(positive, Result::passed);
        double mrr = positive.stream().mapToDouble(r -> r.firstRank() == 0 ? 0 : 1.0 / r.firstRank()).average().orElse(0);
        double recall = positive.stream().mapToDouble(r -> (double) r.retrieved()
                / examples.get(r.example()).evidence().size()).average().orElse(0);
        var usage = new TreeMap<String, Usage>();
        for (Result row : rows) {
            row.usage().forEach((model, u) -> usage.merge(model, u, (a,b) -> new Usage(a.calls() + b.calls(),
                    a.input() + b.input(), a.output() + b.output(), a.unknown() + b.unknown())));
        }
        var times = rows.stream().mapToLong(Result::ms).sorted().toArray();
        return new Metrics(rows.size(), passed, count(rows, r -> "ERROR".equals(r.outcome())),
                count(rows, Result::degraded), positive.size(), count(positive, r -> r.missing().isEmpty()),
                negatives, refused, count(positive, r -> r.firstRank() > 0), mrr, recall, percentile(times, .5),
                percentile(times, .95), usage, usage.values().stream().mapToLong(u -> u.input() + u.output()).sum(),
                cost(usage, rates), semantic ? semanticStats(rows) : null);
    }

    public static Summary summarize(Suite suite, String candidate, String baseline,
                                    List<Result> results, Map<String, Rate> rates) {
        return summarize(suite,candidate,baseline,results,rates,false);
    }

    static Summary summarize(Suite suite, String candidate, String baseline, List<Result> results,
                             Map<String, Rate> rates, boolean semantic) {
        var examples = suite.cases().stream().collect(Collectors.toMap(Example::id, item -> item));
        var selected = select(results, candidate, examples.keySet());
        Metrics score = metrics(selected, examples, rates, semantic);
        Metrics reference = null;
        var regressions = new ArrayList<String>();
        var gains = new ArrayList<String>();
        if (baseline != null) {
            var original = select(results, baseline, examples.keySet());
            reference = metrics(original, examples, rates, semantic);
            for (Example example : suite.cases()) {
                boolean old = joint(original.get(example.id()),semantic);
                boolean now = joint(selected.get(example.id()),semantic);
                if (old && !now) regressions.add(example.id());
                if (!old && now) gains.add(example.id());
            }
        }
        Rules rules = suite.dataset().rules();
        var reasons = new ArrayList<String>();
        if (semantic) {
            if (score.semantic().unavailable() > 0 || reference != null && reference.semantic().unavailable() > 0) {
                reasons.add("语义裁判回执不完整");
            }
            if (score.semantic().joint() * 100 < rules.minPass() * score.count()) reasons.add("规则与语义联合通过率不足");
        }
        if (score.errors() > 0 || score.degraded() > 0) reasons.add("候选存在错误或降级");
        if (reference != null && (reference.errors() > 0 || reference.degraded() > 0)) reasons.add("基线存在错误或降级");
        if (score.refused() != score.negatives()) reasons.add("拒答原因未全部匹配");
        if (score.passed() * 100 < rules.minPass() * score.count()) reasons.add("总通过率不足");
        if (score.covered() * 100 < rules.minCitation() * score.positives()) reasons.add("完整引用率不足");
        if (score.p95() > rules.maxP95()) reasons.add("P95 延迟超限");
        if (score.tokens() > rules.maxTokens()) reasons.add("Token 用量超限");
        if (score.usage().values().stream().anyMatch(u -> u.unknown() > 0)) reasons.add("存在缺失的用量回执");
        if (regressions.size() > rules.maxRegressions()) reasons.add("退步题数超限");
        return new Summary(score, reference, regressions, gains, reasons);
    }
}
