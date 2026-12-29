package com.rerag.service.graph;

import java.text.Normalizer;
import java.util.*;
import java.util.stream.Collectors;

/**
 * One request's authorized graph. Edge direction is preserved in claims, while lookup may
 * travel in either direction (e.g. "who maintains X?" and "what does Y maintain?").
 * Reports are extractive: generated text is never an independent evidence source.
 */
public final class KnowledgeGraph {
    public record Fact(String subject, String relation, String object, String quote) {
        public boolean groundedIn(String text) {
            return label(subject) && label(object) && label(relation)
                    && !key(subject).equals(key(object)) && quote != null && quote.length() <= 380
                    && text.contains(quote) && quote.contains(subject)
                    && quote.contains(object) && quote.contains(relation);
        }

        private static boolean label(String value) {
            return value != null && !value.isBlank() && value.strip().equals(value)
                    && value.length() <= 72 && value.codePoints().noneMatch(Character::isISOControl);
        }
    }

    public record Edge(Fact fact, String chunk, long version, String anchor) {
        String left() { return key(fact.subject()); }
        String right() { return key(fact.object()); }
        String other(String entity) { return entity.equals(left()) ? right() : left(); }
    }

    public record Step(int hop, Edge edge) {}
    public record Community(String topic, List<String> entities, List<Edge> report) {}
    public record View(int nodes, int relations, List<String> seeds, List<Step> path,
                       List<Community> communities, List<String> selected) {}

    private final Map<String, List<Edge>> adjacency = new TreeMap<>();
    private final Map<String, String> labels = new TreeMap<>();
    private final List<Edge> edges;

    public KnowledgeGraph(Collection<Edge> source) {
        edges = source.stream().distinct().sorted(Comparator.comparing(Edge::chunk)
                .thenComparing(e -> e.fact().quote()).thenComparing(Edge::left)
                .thenComparing(Edge::right).thenComparing(e -> e.fact().relation())).toList();
        for (var e : edges) {
            adjacency.computeIfAbsent(e.left(), k -> new ArrayList<>()).add(e);
            adjacency.computeIfAbsent(e.right(), k -> new ArrayList<>()).add(e);
            labels.putIfAbsent(e.left(), e.fact().subject());
            labels.putIfAbsent(e.right(), e.fact().object());
        }
    }

    static String key(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).strip()
                .replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Prefer explicit named anchors. Only use semantic seed chunks when no entity was named. */
    public View search(String question, List<String> seedChunks, boolean global, int hops, int limit) {
        if (hops < 1 || hops > 4 || limit < 1) throw new IllegalArgumentException("Graph budget");
        String q = key(question);
        var seeds = labels.keySet().stream().filter(s -> q.contains(s))
                .sorted(Comparator.comparingInt(String::length).reversed())
                .filter(s -> labels.keySet().stream().noneMatch(other -> other.length() > s.length()
                        && other.contains(s) && q.contains(other))).limit(10).toList();
        if (seeds.isEmpty()) {
            seeds = seedChunks.stream().limit(3).flatMap(c -> edges.stream().filter(e -> e.chunk().equals(c)))
                    .flatMap(e -> java.util.stream.Stream.of(e.left(), e.right())).distinct().limit(6).toList();
        }
        var path = traverse(seeds, q, hops);
        var groups = communities(q, Set.copyOf(seeds));
        var selected = new LinkedHashSet<String>();
        if (global) {
            // Map each community to independent, query-ranked claims. Reduce breadth first so a
            // large community cannot consume the entire evidence budget before another is seen.
            for (int i = 0; i < 6 && selected.size() < limit; i++) {
                for (var group : groups) {
                    if (i < group.report().size()) selected.add(group.report().get(i).chunk());
                    if (selected.size() == limit) break;
                }
            }
        } else {
            path.forEach(s -> selected.add(s.edge().chunk()));
        }
        return new View(labels.size(), edges.size(), seeds.stream().map(labels::get).toList(),
                path, groups, selected.stream().limit(limit).toList());
    }

    private List<Step> traverse(List<String> seeds, String q, int depth) {
        Set<String> seen = new HashSet<>(seeds);
        var frontier = new ArrayList<>(seeds);
        var used = new LinkedHashSet<Edge>();
        List<Step> steps = new ArrayList<>();
        for (int hop = 1; hop <= depth && !frontier.isEmpty(); hop++) {
            var next = new ArrayList<String>();
            for (String vertex : frontier) {
                for (Edge edge : adjacency.get(vertex).stream().sorted(order(q)).toList()) {
                    if (used.add(edge)) steps.add(new Step(hop, edge));
                    if (steps.size() == 80) return List.copyOf(steps);
                    String neighbor = edge.other(vertex);
                    if (seen.add(neighbor)) next.add(neighbor);
                }
            }
            frontier = next;
        }
        return List.copyOf(steps);
    }

    private int score(String question, Edge edge) {
        int score = question.contains(key(edge.fact().relation())) ? 8 : 0;
        if (question.contains(edge.left())) score += 4;
        if (question.contains(edge.right())) score += 4;
        return score;
    }

    private Comparator<Edge> order(String q) {
        return Comparator.<Edge>comparingInt(e -> score(q, e)).reversed()
                .thenComparing(Edge::chunk);
    }

    private List<Community> communities(String q, Set<String> seeds) {
        Map<String, String> cluster = partition();
        Map<String, List<String>> members = new TreeMap<>();
        cluster.forEach((v, c) -> members.computeIfAbsent(c, k -> new ArrayList<>()).add(v));
        var reports = new ArrayList<Community>();
        for (var vertices : members.values()) {
            vertices.sort(Comparator.<String>comparingInt(v -> adjacency.get(v).size()).reversed()
                    .thenComparing(Comparator.naturalOrder()));
            var byChunk = new LinkedHashMap<String, Edge>();
            vertices.stream().flatMap(v -> adjacency.get(v).stream()).distinct().sorted(order(q))
                    .forEach(e -> byChunk.putIfAbsent(e.chunk(), e));
            String topic = vertices.stream().limit(3).map(labels::get).collect(Collectors.joining(" · "));
            var report = byChunk.values().stream().limit(6).toList();
            reports.add(new Community(topic, vertices.stream().map(labels::get).toList(), report));
        }
        reports.sort(Comparator.<Community>comparingInt(c ->
                c.report().stream().mapToInt(e -> score(q, e)).max().orElse(0)
                + (c.entities().stream().map(KnowledgeGraph::key).anyMatch(seeds::contains) ? 10 : 0))
                .reversed().thenComparing(Community::topic));
        return List.copyOf(reports);
    }

    /** Deterministic local moving phase of modularity optimization on the undirected multigraph.
     * Remove v's degree from its community before comparing k_in - k_v * volume / (2m). */
    private Map<String, String> partition() {
        var group = new TreeMap<String, String>();
        var volume = new HashMap<String, Integer>();
        adjacency.forEach((v, links) -> {
            group.put(v, v);
            volume.put(v, links.size());
        });
        for (int pass = 0; pass < 12; pass++) {
            boolean changed = false;
            for (var v : adjacency.keySet()) {
                var neighbors = adjacency.get(v);
                String previous = group.get(v);
                int degree = neighbors.size();
                volume.merge(previous, -degree, Integer::sum);
                var weights = new TreeMap<String, Integer>();
                weights.put(previous, 0);
                for (Edge link : neighbors) weights.merge(group.get(link.other(v)), 1, Integer::sum);
                String best = previous;
                double bestGain = weights.get(previous) - degree * (double) volume.get(previous) / (2 * edges.size());
                for (var entry : weights.entrySet()) {
                    double gain = entry.getValue() - degree * (double) volume.get(entry.getKey()) / (2 * edges.size());
                    if (gain > bestGain + 1e-9) {
                        best = entry.getKey();
                        bestGain = gain;
                    }
                }
                group.put(v, best);
                volume.merge(best, degree, Integer::sum);
                changed |= !best.equals(previous);
            }
            if (!changed) break;
        }
        return group;
    }
}
