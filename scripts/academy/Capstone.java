import java.util.*;

/** 从空函数拼出一个最小 RAG。价格、渠道和日期均为教学样本。 */
public class Capstone {
    record Doc(String id, String channel, int from, int until, String title, String price) {}
    record Reply(String answer, String source) {}
    static final List<Doc> book = List.of(
            new Doc("app", "手机", 1, 31, "青芽", "10 GEL"),
            new Doc("old", "营业厅", 1, 15, "青芽", "25 GEL"),
            new Doc("shop", "营业厅", 15, 31, "青芽", "30 GEL"));

    // TODO 1 只保留相同渠道且在 [from, until) 生效的资料
    static List<Doc> scope(String channel, int day) {
        return book.stream().filter(d -> d.channel.equals(channel) && day >= d.from && day < d.until).toList();
    }

    // TODO 2 只在授权范围内召回标题出现在问题里的片段
    static List<Doc> search(String q, List<Doc> allowed) {
        return allowed.stream().filter(d -> q.contains(d.title)).toList();
    }

    // TODO 3 用模板代替模型。没有唯一证据时拒答
    static Reply generate(List<Doc> hits) {
        if (hits.size() != 1) return new Reply("拒答", "");
        Doc d = hits.getFirst();
        return new Reply(d.price, d.id);
    }

    // TODO 4 必须能从这次的候选中同时核对来源和带单位的金额
    static boolean verified(Reply result, List<Doc> hits) {
        return hits.stream().anyMatch(d -> d.id.equals(result.source) && d.price.equals(result.answer));
    }

    // TODO 5 组装上述步骤，校验失败一律拒答
    static Reply ask(String q, String channel, int day) {
        var hits = search(q, scope(channel, day));
        var draft = generate(hits);
        return verified(draft, hits) ? draft : new Reply("拒答", "");
    }

    static void check(boolean ok, String test) {
        if (!ok) throw new AssertionError(test);
    }

    public static void main(String[] args) {
        check(scope("营业厅", 15).equals(List.of(book.get(2))), "切换日");
        check(search("青芽", List.of()).isEmpty(), "不得跨范围查找");
        check(generate(book).source.isEmpty(), "歧义");
        check(!verified(new Reply("30 GB", "shop"), book), "单位错");
        check(!verified(new Reply("30 GEL", "old"), book), "引错版本");
        check(ask("青芽月费", "营业厅", 14).equals(new Reply("25 GEL", "old")), "旧价");
        check(ask("青芽月费", "营业厅", 15).equals(new Reply("30 GEL", "shop")), "新价");
        check(ask("青芽月费", "手机", 15).equals(new Reply("10 GEL", "app")), "跨渠道");
        check(ask("青芽月费", "匿名", 15).answer.equals("拒答"), "未授权");
        check(ask("白云月费", "营业厅", 15).answer.equals("拒答"), "无资料");
        System.out.println("PASS 19");
    }
}
