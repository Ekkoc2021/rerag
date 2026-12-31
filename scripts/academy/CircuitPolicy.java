import java.util.List;
import java.util.Set;

public class CircuitPolicy {
    enum Goal { ROLE, PROCEDURE, APPROVAL, COUNT, DURATION }
    record Clause(String document, int version, Goal goal, String body) {}

    // TODO 1 只允许使用授权手册的生效版本，条款必须有正文。
    static boolean visible(Clause row, Set<String> allowed, int version) {
        return allowed.contains(row.document()) && row.version()==version && !row.body().isBlank();
    }

    // TODO 2 每个子问都要有直接依据，同一字段出现矛盾时整题停止。
    static boolean supported(Set<Goal> asked, List<Clause> rows, Set<String> allowed, int version) {
        if (asked.isEmpty()) return false;
        for (var goal : asked) {
            long values = rows.stream().filter(r -> visible(r, allowed, version) && r.goal()==goal)
                    .map(Clause::body).distinct().count();
            if (values!=1) return false;
        }
        return true;
    }

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    public static void main(String[] args) {
        var role = new Clause("line", 2, Goal.ROLE, "经理提交");
        var old = new Clause("line", 1, Goal.PROCEDURE, "线下办理");
        var hidden = new Clause("other", 2, Goal.PROCEDURE, "在线申请");
        var time = new Clause("line", 2, Goal.DURATION, "持续三十分钟");
        var rows = List.of(role, old, hidden, time, role);
        var grant = Set.of("line");
        check(supported(Set.of(Goal.ROLE,Goal.DURATION),rows,grant,2),"两项完整且重复原句可去重");
        check(!supported(Set.of(),rows,grant,2),"没有问题不能算答对");
        check(!supported(Set.of(Goal.ROLE,Goal.PROCEDURE),rows,grant,2),"不能漏掉流程或跨库补齐");
        check(!supported(Set.of(Goal.ROLE),rows,Set.of(),2),"无权访问");
        check(!supported(Set.of(Goal.COUNT),rows,grant,2),"时长不能代替次数");
        check(!supported(Set.of(Goal.APPROVAL),rows,grant,2),"岗位不能承诺结果");
        check(!visible(new Clause("line",2,Goal.COUNT," "),grant,2),"空条款");
        check(!supported(Set.of(Goal.ROLE),List.of(role,new Clause("line",2,Goal.ROLE,"仅总监提交")),grant,2),"冲突");
        System.out.println("PASS 20");
    }
}
