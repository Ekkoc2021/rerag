import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.*;

/** Run from the repository root with JDK 21. All fixtures are synthetic. */
public class OperatorLab {
    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("init")) {
            create(args[1]);
            return;
        }
        String group = args.length == 0 ? "all" : args[0];
        if (args.length > 1) throw new IllegalArgumentException("Expected all, NN or init NN");
        if (group.equals("all")) {
            for (int i = 1; i <= 18; i++) run(String.format(Locale.ROOT, "%02d", i));
        } else {
            run(group);
        }
    }

    private static void run(String id) {
        switch (id) {
            case "01" -> test01();
            case "02" -> test02();
            case "03" -> test03();
            case "04" -> test04();
            case "05" -> test05();
            case "06" -> test06();
            case "07" -> test07();
            case "08" -> test08();
            case "09" -> test09();
            case "10" -> test10();
            case "11" -> test11();
            case "12" -> test12();
            case "13" -> test13();
            case "14" -> test14();
            case "15" -> test15();
            case "16" -> test16();
            case "17" -> test17();
            case "18" -> test18();
            default -> throw new IllegalArgumentException("Expected 01..18");
        }
        System.out.println("PASS " + id);
    }

    // Keep only the selected signature, local data types and examples in the worksheet.
    private static void create(String id) throws Exception {
        if (!id.matches("0[1-9]|1[0-8]")) throw new IllegalArgumentException("Expected 01..18");
        String source = Files.readString(Path.of("docs/backend28/OperatorLab.java"));
        String imports = source.substring(0, source.indexOf("/**"));
        String shared = source.substring(source.indexOf("\n    static void eq(") + 1,
                source.indexOf("\n    // Lesson 01") + 1);
        int start = source.indexOf("\n    // Lesson " + id) + 1;
        int body = source.indexOf(" {", source.indexOf("    static ", start)) + 2;
        int test = source.indexOf("    static void test" + id, body);
        int end = source.indexOf("    // End " + id, test);
        String name = "Practice" + id;
        String exercise = imports + "public class " + name + " {\n" + shared
                + source.substring(start, body) + "\n        throw new UnsupportedOperationException(\"TODO " + id
                + "\");\n    }\n\n" + source.substring(test, end)
                + "    public static void main(String[] args) {\n        test" + id
                + "();\n        System.out.println(\"PASS " + id + "\");\n    }\n}\n";
        Path file = Path.of(name + ".java");
        Files.writeString(file, exercise, StandardOpenOption.CREATE_NEW);
        System.out.println("Created " + file);
    }

    static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    static void reject(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException correct) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    // Lesson 01 · 一次问答怎样走完后端
    static String route(boolean blocked, boolean gap, boolean ready, int round) {
        if (blocked) return "STOP";
        if (gap && round < 2) return "REPLAN";
        return !gap && ready ? "GENERATE" : "STOP";
    }

    static void test01() {
        eq("REPLAN", route(false, true, false, 1));
        eq("STOP", route(true, true, false, 1));
        eq("STOP", route(false, true, false, 2));
        eq("GENERATE", route(false, false, true, 1));
    }
    // End 01

    // Lesson 02 · 从上传装维手册到发布证据
    static Set<String> removed(Set<String> old, Set<String> next, Set<String> recorded) {
        if (recorded != null) {
            if (!recorded.equals(next)) throw new IllegalArgumentException("version conflict");
            return Set.of();
        }
        var result = new HashSet<>(old);
        result.removeAll(next);
        return result;
    }

    static void test02() {
        var old = Set.of("地址", "预约");
        var next = Set.of("地址", "核验");
        eq(Set.of("预约"), removed(old, next, null));
        eq(Set.of(), removed(old, next, next));
        reject(() -> removed(old, next, old));
    }
    // End 02

    // Lesson 03 · 切片边界、父子块与上下文
    static List<String> windows(String text, int width, int overlap) {
        if (overlap < 0 || overlap >= width) throw new IllegalArgumentException();
        var result = new ArrayList<String>();
        for (int start = 0; start < text.length();) {
            int size = Math.min(width, text.codePointCount(start, text.length()));
            int end = text.offsetByCodePoints(start, size);
            result.add(text.substring(start, end));
            if (end == text.length()) break;
            start = text.offsetByCodePoints(end, -overlap);
        }
        return result;
    }

    static void test03() {
        eq(List.of("北🛠桥", "桥机房"), windows("北🛠桥机房", 3, 1));
        eq(List.of(), windows("", 1, 0));
        reject(() -> windows("x", 2, 2));
    }
    // End 03

    // Lesson 04 · Embedding 如何把问题变成向量
    static double cosine(double[] a, double[] b) {
        if (a.length != b.length) throw new IllegalArgumentException();
        double dot = 0, x = 0, y = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            x += a[i] * a[i];
            y += b[i] * b[i];
        }
        double score = dot / (Math.sqrt(x) * Math.sqrt(y));
        if (!Double.isFinite(score)) throw new IllegalArgumentException();
        return score;
    }

    static void test04() {
        double[] a = {1, 0};
        eq(0.6, cosine(a, new double[]{3, 4}));
        eq(0.6, cosine(a, new double[]{30, 40}));
        eq(-1.0, cosine(a, new double[]{-1, 0}));
        reject(() -> cosine(a, new double[2]));
        reject(() -> cosine(a, new double[]{1}));
        reject(() -> cosine(a, new double[]{Double.NaN, 1}));
    }
    // End 04

    // Lesson 05 · Milvus 的集合、近邻索引与版本回查
    record Hit(String id, int rev) {}

    static List<String> hydrate(long start, long end, List<Hit> hits, Map<String, Integer> live) {
        if (start != end) throw new IllegalArgumentException("stale");
        return hits.stream().filter(h -> Objects.equals(live.get(h.id()), h.rev()))
                .map(Hit::id).toList();
    }

    static void test05() {
        var hits = List.of(new Hit("旧", 1), new Hit("桥", 2), new Hit("密", 1));
        eq(List.of("桥"), hydrate(8, 8, hits, Map.of("旧", 2, "桥", 2)));
        reject(() -> hydrate(8, 9, hits, Map.of()));
    }
    // End 05

    // Lesson 06 · Elasticsearch、BM25 与生效边界
    static boolean eligible(Instant at, Instant from, Instant until, boolean withdrawn) {
        return !withdrawn && (from == null || !at.isBefore(from))
                && (until == null || at.isBefore(until));
    }

    static void test06() {
        Instant may = Instant.parse("2026-05-01T00:00:00Z");
        eq(true, eligible(may.minusSeconds(1), null, may, false));
        eq(false, eligible(may, null, may, false));
        eq(true, eligible(may, may, null, false));
        eq(false, eligible(may, may, null, true));
    }
    // End 06

    // Lesson 07 · 混合召回与 RRF 名次融合
    static List<String> fuse(int k, List<List<String>> legs) {
        if (k <= 0) throw new IllegalArgumentException();
        Map<String, Double> scores = new HashMap<>();
        for (var leg : legs) {
            int rank = 0;
            for (String id : new LinkedHashSet<>(leg)) {
                scores.merge(id, 1.0 / (k + ++rank), Double::sum);
            }
        }
        return scores.keySet().stream()
                .sorted(Comparator.<String>comparingDouble(scores::get).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    static void test07() {
        var legs = List.of(List.of("A", "A", "B"), List.of("C", "B"));
        eq(List.of("B", "A", "C"), fuse(2, legs));
        eq(List.of("A", "B"), fuse(2, List.of(List.of("B"), List.of("A"))));
        reject(() -> fuse(0, legs));
    }
    // End 07

    // Lesson 08 · 精排服务怎样改顺序又不改证据
    static List<String> reorder(List<String> pool, List<Integer> order, int limit) {
        int n = Math.min(limit, pool.size());
        if (order.size() != n || new HashSet<>(order).size() != n
                || order.stream().anyMatch(i -> i < 0 || i >= pool.size())) {
            return List.copyOf(pool.subList(0, n));
        }
        return order.stream().map(pool::get).toList();
    }

    static void test08() {
        var pool = List.of("A", "B", "C");
        eq(List.of("C", "A"), reorder(pool, List.of(2, 0), 2));
        eq(List.of("A", "B"), reorder(pool, List.of(2, 2), 2));
        eq(List.of("A", "B"), reorder(pool, List.of(2, 9), 2));
        eq(List.of("A", "B"), reorder(pool, List.of(2), 2));
    }
    // End 08

    // Lesson 09 · 问题改写、意图识别与检索规划
    record Query(String text, Map<String, String> scope) {}

    static List<Query> plan(List<String> phrases, Map<String, String> scope) {
        if (phrases.isEmpty() || phrases.size() > 5) throw new IllegalArgumentException();
        var result = new ArrayList<Query>();
        for (String phrase : phrases) {
            if (phrase.isBlank()) throw new IllegalArgumentException();
            result.add(new Query(phrase.strip(), Map.copyOf(scope)));
        }
        return List.copyOf(result);
    }

    static void test09() {
        var scope = new HashMap<>(Map.of("渠道", "门店"));
        var result = plan(List.of(" 生效日 ", "纸质"), scope);
        scope.put("渠道", "客户端");
        eq(new Query("生效日", Map.of("渠道", "门店")), result.getFirst());
        eq(2, result.size());
        reject(() -> plan(Collections.nCopies(6, "x"), scope));
        reject(() -> plan(List.of(" "), scope));
        reject(() -> plan(List.of(), scope));
    }
    // End 09

    // Lesson 10 · 多轮对话、连续历史与幂等重放
    record Msg(String text, int cost) {}

    static List<Msg> recent(List<Msg> history, int budget, int limit) {
        var result = new ArrayDeque<Msg>();
        for (int i = history.size() - 1; i >= 0 && result.size() < limit; i--) {
            Msg m = history.get(i);
            if (m.cost() > budget) break;
            result.addFirst(m);
            budget -= m.cost();
        }
        return List.copyOf(result);
    }

    static void test10() {
        var a = new Msg("青芽", 1);
        var b = new Msg("改问森林", 9);
        var c = new Msg("多少", 2);
        var history = List.of(a, b, c);
        eq(List.of(c), recent(history, 4, 3));
        eq(List.of(b, c), recent(history, 15, 2));
        eq(List.of(), recent(history, 1, 3));
    }
    // End 10

    // Lesson 11 · 提示词、证据编号和 Token 预算
    static int estimate(String text) {
        int run = 0, count = 0;
        for (int cp : text.codePoints().toArray()) {
            if (cp < 128) run++;
            else {
                count += (run + 3) / 4 + 1;
                run = 0;
            }
        }
        return count + (run + 3) / 4;
    }

    static void test11() {
        eq(4, estimate("青芽30 GEL"));
        eq(3, estimate("ab北cd"));
        eq(1, estimate("🛠"));
        eq(0, estimate(""));
    }
    // End 11

    // Lesson 12 · 幻觉治理、逐句核验与拒答归因
    record Fact(int value, String unit) {}

    static boolean grounded(Fact claim, List<String> refs, Map<String, Set<Fact>> evidence) {
        if (refs.isEmpty() || !evidence.keySet().containsAll(refs)) return false;
        return refs.stream().anyMatch(id -> evidence.get(id).contains(claim));
    }

    static void test12() {
        Fact fee = new Fact(30, "GEL");
        var facts = Map.of("A", Set.of(fee), "B", Set.of(new Fact(45, "GB")));
        eq(true, grounded(fee, List.of("A"), facts));
        eq(false, grounded(fee, List.of("B"), facts));
        eq(false, grounded(new Fact(30, "GB"), List.of("A", "B"), facts));
        eq(false, grounded(fee, List.of("A", "X"), facts));
    }
    // End 12

    // Lesson 13 · GraphRAG、多跳证据和确定性直查
    record Edge(String to, String ref) {}

    static List<String> follow(String site, Map<String, List<Edge>> graph) {
        var seen = new HashSet<>(Set.of(site));
        var refs = new ArrayList<String>();
        String at = site;
        while (refs.size() < 3) {
            var edges = graph.getOrDefault(at, List.of());
            if (edges.size() != 1) return List.of();
            Edge edge = edges.getFirst();
            if (!seen.add(edge.to())) return List.of();
            refs.add(edge.ref());
            at = edge.to();
        }
        return refs;
    }

    static void test13() {
        var g = new HashMap<String, List<Edge>>();
        g.put("桥", List.of(new Edge("设备", "a")));
        g.put("型号", List.of(new Edge("组", "c")));
        eq(List.of(), follow("桥", g));
        g.put("设备", List.of(new Edge("型号", "b")));
        eq(List.of("a", "b", "c"), follow("桥", g));
        g.put("设备", List.of(new Edge("桥", "b")));
        eq(List.of(), follow("桥", g));
        g.put("设备", List.of(new Edge("甲", "b"), new Edge("乙", "d")));
        eq(List.of(), follow("桥", g));
    }
    // End 13

    // Lesson 14 · OCR、扫描页和复杂表格
    static String review(int confidence, String expected, String actual) {
        String a = expected.strip().replaceAll("[ \\t]+", " ");
        String b = actual.strip().replaceAll("[ \\t]+", " ");
        return confidence >= 65 && confidence <= 100 && !a.isEmpty() && a.equals(b)
                ? "READY" : "HOLD";
    }

    static void test14() {
        String record = "湖光 90 元";
        eq("READY", review(94, record, " 湖光   90 元 "));
        eq("HOLD", review(87, record, "湖区 90 元"));
        eq("HOLD", review(99, record, "湖光 190 元"));
        eq("HOLD", review(64, record, record));
    }
    // End 14

    // Lesson 15 · 缓存一致性与索引更新
    record Key(String question, Set<String> spaces, int time, long epoch, String pipeline) {}

    static boolean reusable(Key saved, Key query, long afterRead) {
        return saved.equals(query) && query.epoch() == afterRead && !query.spaces().isEmpty();
    }

    static void test15() {
        var key = new Key("价格", Set.of("厅"), 5, 8, "v1");
        eq(true, reusable(key, key, 8));
        eq(false, reusable(key, key, 9));
        eq(false, reusable(key, new Key("价格", Set.of("内"), 5, 8, "v1"), 8));
        eq(false, reusable(key, new Key("价格", Set.of("厅"), 4, 8, "v1"), 8));
        eq(false, reusable(key, new Key("价格", Set.of("厅"), 5, 8, "v2"), 8));
    }
    // End 15

    // Lesson 16 · 从身份到引用的权限隔离
    record Doc(String id, String space) {}

    static List<String> visible(Set<String> grants, Set<String> applicable, List<Doc> docs) {
        return docs.stream().filter(d -> grants.contains(d.space()))
                .filter(d -> applicable.contains(d.space())).map(Doc::id).toList();
    }

    static void test16() {
        var docs = List.of(new Doc("端口", "staff"), new Doc("预约", "care"));
        var both = Set.of("care", "staff");
        eq(List.of("端口"), visible(Set.of("staff"), both, docs));
        eq(List.of("预约"), visible(Set.of("care"), both, docs));
        eq(List.of(), visible(Set.of("care"), Set.of("staff"), docs));
        eq(List.of(), visible(Set.of(), both, docs));
    }
    // End 16

    // Lesson 17 · 质量评测、语义裁判与上线判断
    record Vote(int correct, int grounded, int complete) {}

    static String verdict(List<Vote> votes) {
        if (votes.size() < 2 || votes.size() > 3) throw new IllegalArgumentException();
        int passed = 0;
        for (Vote vote : votes) {
            for (int score : List.of(vote.correct(), vote.grounded(), vote.complete())) {
                if (score < 0 || score > 2) throw new IllegalArgumentException();
            }
            if (vote.equals(new Vote(2, 2, 2))) passed++;
        }
        if (votes.size() == 2 && !votes.getFirst().equals(votes.getLast())) return "MORE";
        return passed >= 2 ? "PASS" : "FAIL";
    }

    static void test17() {
        Vote ok = new Vote(2, 2, 2);
        Vote partial = new Vote(2, 2, 1);
        eq("PASS", verdict(List.of(ok, ok)));
        eq("MORE", verdict(List.of(partial, ok)));
        eq("PASS", verdict(List.of(partial, ok, ok)));
        eq("FAIL", verdict(List.of(partial, new Vote(1, 2, 2), new Vote(2, 1, 2))));
        reject(() -> verdict(List.of(ok, new Vote(3, 2, 2))));
    }
    // End 17

    // Lesson 18 · 高峰压测、模型熔断与持续监控
    record Stats(int missed, int perThousand, int p95) {}

    static Stats summarize(int planned, List<Integer> ms, int passed) {
        if (planned <= 0 || ms.size() > planned || passed < 0 || passed > ms.size()
                || ms.stream().anyMatch(x -> x < 0)) throw new IllegalArgumentException();
        var sorted = ms.stream().sorted().toList();
        int rank = (int) Math.ceil(0.95 * sorted.size());
        return new Stats(planned - sorted.size(), (int) (1000L * passed / planned),
                rank == 0 ? -1 : sorted.get(rank - 1));
    }

    static void test18() {
        var times = java.util.stream.IntStream.rangeClosed(1, 40).boxed().toList();
        eq(new Stats(14, 740, 38), summarize(54, times, 40));
        eq(new Stats(14, 722, 38), summarize(54, times, 39));
        eq(new Stats(2, 0, -1), summarize(2, List.of(), 0));
        reject(() -> summarize(1, List.of(2), 2));
    }
    // End 18
}
