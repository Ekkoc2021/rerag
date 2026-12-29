import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** JDK 21 teaching examples. No network, credentials, libraries or inference service. */
public class TinyRag {
    record Row(String id, String space, String channel, LocalDate until, String fact) {
        boolean eligible(Set<String> grants, String channel, LocalDate on) {
            return grants.contains(space) && this.channel.equals(channel)
                    && (until == null || on.isBefore(until));
        }
    }

    static final List<Row> ROWS = List.of(
        new Row("web", "retail", "app", null, "青芽 月费 10 GEL"),
        new Row("expired", "retail", "shop", LocalDate.parse("2026-05-01"), "青芽 月费 20 GEL"),
        new Row("staff", "staff", "shop", null, "青芽 内部 演示"),
        new Row("counter", "retail", "shop", null, "青芽 月费 30 GEL")
    );

    // This small extractor deliberately refuses ambiguous ties instead of inventing facts.
    static String ask(String keyword, String channel, LocalDate on, Set<String> grants) {
        var hits = ROWS.stream().filter(r -> r.eligible(grants, channel, on))
                .filter(r -> r.fact().contains(keyword)).toList();
        if (hits.isEmpty()) return "NO_EVIDENCE";
        if (hits.size() != 1) return "AMBIGUOUS";
        Row source = hits.getFirst();
        return source.fact() + " [" + source.id() + "]";
    }

    record Point(String id, double x, double y) {
        double norm() { return Math.hypot(x, y); }
        double dot(Point other) { return x * other.x + y * other.y; }
        double cosine(Point other) {
            if (norm() == 0 || other.norm() == 0) throw new IllegalArgumentException("zero vector");
            return dot(other) / (norm() * other.norm());
        }
    }

    static final Point Q = new Point("query", 1, 0);
    static final List<Point> POINTS = List.of(
        new Point("A", 1, 1), new Point("B", 0, 2), new Point("C", 9, 1));

    static String nearest(List<Point> points) {
        return points.stream().max(Comparator.comparingDouble(Q::cosine)).orElseThrow().id();
    }

    static void vectors() {
        for (Point p : POINTS)
            System.out.printf("%s dot=%.1f cos=%.4f%n", p.id(), Q.dot(p), Q.cosine(p));
        Point longer = new Point("A2", 10, 10);
        System.out.printf("A2 dot=%.1f cos=%.4f%n", Q.dot(longer), Q.cosine(longer));
    }

    static void candidateBudget() {
        String gold = nearest(POINTS);
        for (int n = 1; n <= POINTS.size(); n++) {
            String chosen = nearest(POINTS.subList(0, n));
            System.out.printf("scanned=%d top=%s exact=%s hit=%b%n", n, chosen, gold, chosen.equals(gold));
        }
    }

    static double bm25(int frequency, int length, int df) {
        // A single term in a fixed example corpus of 10 documents, mean length 100.
        double k1 = 1.2, b = 0.75;
        double idf = Math.log(1 + (10 - df + .5) / (df + .5));
        double denominator = frequency + k1 * (1 - b + b * length / 100.0);
        return idf * frequency * (k1 + 1) / denominator;
    }

    static void lexical() {
        for (int tf : List.of(1, 2, 10))
            System.out.printf("tf=%d score=%.4f%n", tf, bm25(tf, 100, 2));
        System.out.printf("long=%.4f common=%.4f%n", bm25(2, 200, 2), bm25(2, 100, 8));
    }

    static void fusion() {
        for (double w : List.of(.45, .75)) {
            // A has ranks 1 and 4. B has ranks 3 and 1.
            double a = w / 61 + (1 - w) / 64;
            double b = w / 63 + (1 - w) / 61;
            System.out.printf("weight=%.2f A=%.7f B=%.7f first=%s%n", w, a, b, a > b ? "A" : "B");
        }
    }

    static void budget() {
        record Passage(String name, int cost) {}
        var history = new Passage("old-chat", 70);
        var price = new Passage("price", 40);
        var condition = new Passage("condition", 30);
        for (var order : List.of(List.of(history, price, condition), List.of(price, condition, history))) {
            int remaining = 100;
            for (var piece : order) {
                if (piece.cost() > remaining) continue;
                System.out.print(piece.name() + " ");
                remaining -= piece.cost();
            }
            System.out.println("remaining=" + remaining);
        }
    }

    static void relations() {
        record Edge(String from, String to, String source, String space) {}
        var graph = List.of(new Edge("room", "projector", "D1", "desk"),
                            new Edge("projector", "repair", "D2", "staff"));
        for (var grants : List.of(Set.of("desk"), Set.of("desk", "staff"))) {
            var visible = graph.stream().filter(e -> grants.contains(e.space())).toList();
            var answers = visible.stream().filter(e -> e.from().equals("room"))
                    .flatMap(a -> visible.stream().filter(b -> b.from().equals(a.to()))
                            .map(b -> b.to() + " [" + a.source() + "," + b.source() + "]")).toList();
            System.out.println(answers.isEmpty() ? "NO_EVIDENCE" : answers);
        }
    }

    public static void main(String[] args) {
        System.setOut(new java.io.PrintStream(System.out, true, java.nio.charset.StandardCharsets.UTF_8));
        Locale.setDefault(Locale.ROOT);
        switch (args.length == 0 ? "ask" : args[0]) {
            case "ask" -> {
                var on = LocalDate.parse("2026-06-01");
                var keyword = args.length > 1 ? args[1] : "青芽";
                for (var channel : List.of("shop", "app", "kiosk"))
                    System.out.println(channel + " " + ask(keyword, channel, on, Set.of("retail")));
                System.out.println("no-grants " + ask(keyword, "shop", on, Set.of()));
            }
            case "vectors" -> vectors();
            case "scan" -> candidateBudget();
            case "bm25" -> lexical();
            case "fusion" -> fusion();
            case "budget" -> budget();
            case "graph" -> relations();
            default -> throw new IllegalArgumentException("ask, vectors, scan, bm25, fusion, budget or graph");
        }
    }
}
