package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceQuery;
import java.util.List;
import java.util.regex.Pattern;

/** Split independently searchable public/internal clauses without carrying the public
 * qualifier into the internal clause. Both searches retain the full authorization scope. */
final class CompoundPlan {
    private CompoundPlan() {}

    private static final Pattern BOUNDARY = Pattern.compile("(?:以及|和|与|，|,|；|;)(?=内部|后台|后端)");
    private static final Pattern TOPIC = Pattern.compile(
            "^([^，。！？,;]{1,36}?)(?:在[^，。！？,;]{1,12}的|的|向|需要|应当|应该|要)(.+)$");

    static List<SubQuestion> split(String question, RequestScope scope, int limit) {
        if (scope.grantedSpaces().size() < 2 || scope.courseOnly() || question.length() > 150)
            return List.of();
        String[] parts = BOUNDARY.split(question.strip(), -1);
        if (parts.length != 2 || parts[1].length() < 5 || parts[0].contains("如果")
                || question.contains("是否") || question.contains("比较")) return List.of();
        var topic = TOPIC.matcher(parts[0]);
        if (!topic.matches() || topic.group(1).isBlank()) return List.of();
        String left = parts[0].strip();
        if (topic.group(1).endsWith("故障")) {
            left = left.replaceFirst("向(.{1,10})提供哪些信息$", "报修时向$1提供哪些信息");
        }
        String right = topic.group(1) + "的" + parts[1].replaceFirst("分别(?=是什么|是哪个)", "");
        return List.of(part("s1", left, scope, limit), part("s2", right, scope, limit));
    }

    private static SubQuestion part(String id, String question, RequestScope scope, int limit) {
        return new SubQuestion(id, question,
                new EvidenceQuery.Request(question, scope.dimensions(), scope.asOf(), limit));
    }
}
