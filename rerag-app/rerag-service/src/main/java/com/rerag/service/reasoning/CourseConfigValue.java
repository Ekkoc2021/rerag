package com.rerag.service.reasoning;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.regex.Pattern;

/** A registry name or a code comment cannot substantiate a configuration assignment. */
final class CourseConfigValue {
    private static final String KEY = "([a-zA-Z_][a-zA-Z0-9_.-]{0,99})";
    private static final String VALUE = "([a-zA-Z0-9_./-]{1,120})";
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?m)^\\h*[\"']?" + KEY + "[\"']?\\h*[:=]\\h*([\"']?)" + VALUE
            + "\\2\\h*,?\\h*(?:#[^\\r\\n]*)?$");
    private static final Pattern RESULT = Pattern.compile(
            "\\h*" + KEY + "\\h*[:：=]\\h*" + VALUE + "\\h*\\[e[0-9]+]\\h*[。]?\\h*");

    private CourseConfigValue() {}

    static boolean requested(String question) {
        boolean yamlPair = question.matches("(?is).*ya?ml.*") && question.contains("字段") && question.contains("值");
        return (question.contains("配置") && question.contains("字符串") || yamlPair)
                && !question.contains("多个") && !question.contains("分别");
    }

    static boolean supported(String answer, List<EvidenceHit> sources) {
        var pair = RESULT.matcher(answer);
        if (!pair.matches() || sources.size()!=1) return false;
        var source = ASSIGNMENT.matcher(PromptText.evidenceText(sources.getFirst().text()));
        boolean found = false;
        while (source.find()) {
            if (pair.group(1).equals(source.group(1))) {
                if (!pair.group(2).equals(source.group(3))) return false;
                found = true;
            }
        }
        return found;
    }
}
