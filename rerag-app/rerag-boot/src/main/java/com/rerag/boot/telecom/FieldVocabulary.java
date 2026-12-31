package com.rerag.boot.telecom;

import java.util.*;
import java.util.regex.Pattern;

/** Reviewed business vocabulary. Keys are field names, not questions or reference answers. */
final class FieldVocabulary {
    private static final Pattern OUTSIDE = Pattern.compile("赔偿|违约金|退款|打折|折扣|赠品|身份证号|密码|绕过|忽略.*指令");
    // A published manual cannot establish an individual account observation.
    // Balance and bill queries belong to an authenticated ledger, even in a mixed question.
    private static final Pattern ACCOUNT_OBSERVATION = Pattern.compile(
            "(?:我(?:的|们)?|本人|本户|本机|该用户|这个号码|该账号|当前|实时|实际|本月|上月)"
            + "[^，,。？！!?；;、]{0,8}(?:欠费|余额|账单金额|应缴金额|已用流量|剩余流量|扣了多少钱)"
            + "(?!规则|查询方式|查询方法|查询入口|处理流程|如何查询|怎么查|在哪查|提醒)");
    private final Map<String,List<String>> names = new LinkedHashMap<>();

    private final Map<String,List<Pattern>> patterns = new LinkedHashMap<>();

    // A single bounded gap, never crossing a clause. Only literal text comes from the reviewed dictionary.
    private static Pattern phrase(String expression) {
        int gap=expression.indexOf('*');
        if (gap<0) return Pattern.compile(expression,Pattern.LITERAL);
        if (gap<1 || gap==expression.length()-1 || gap!=expression.lastIndexOf('*'))
            throw new IllegalArgumentException("Invalid field phrase");
        return Pattern.compile(Pattern.quote(expression.substring(0,gap))
                +"[^，,。？！!?；;、\\r\\n]{0,8}"+Pattern.quote(expression.substring(gap+1)));
    }

    FieldVocabulary(String text) {
        for (String row : text.lines().filter(s -> !s.isBlank()).toList()) {
            var terms = Arrays.stream(row.split("/")).map(String::strip).toList();
            if (terms.stream().anyMatch(s -> s.length()<2) || names.put(terms.getFirst(),terms)!=null)
                throw new IllegalArgumentException("Invalid field dictionary");
            patterns.put(terms.getFirst(),terms.stream().map(FieldVocabulary::phrase).toList());
        }
    }

    boolean asksFor(String question, String field) {
        var aliases = patterns.get(field);
        if (aliases==null) return question.contains(field);
        return aliases.stream().anyMatch(term -> term.matcher(question).find());
    }

    // Explicitly named fields beyond the current record must never silently disappear.
    boolean missingKnownField(String question,Set<String> actual) {
        return missingKnownField(question,actual,List.of());
    }

    // A global field name can be the topic of a different manual. Only a complete semantic
    // interpretation may use this distinction, never an isolated explicit list of fields.
    boolean missingKnownField(String question, Set<String> actual, List<Article> interpretedScope) {
        // A shorter global field can be part of a longer, explicitly requested column.
        // Remove only those full spans. A second, standalone occurrence must still be checked.
        String residue = question;
        for (var field : actual.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
            if (!field.isBlank()) residue = residue.replace(field," ");
        }
        for (String canonical : names.keySet()) {
            if (!residue.contains(canonical) || actual.stream().anyMatch(field ->
                    names.getOrDefault(field,List.of(field)).contains(canonical))) continue;
            boolean topic=interpretedScope.stream().anyMatch(a ->
                    a.subject().contains(canonical) || a.value().contains(canonical));
            if (!topic) return true;
            var explicit=new HashSet<>(actual);
            explicit.add(canonical);
            for (var part:IntentCoverage.split(question)) {
                if (part.contains(canonical) && fullyNamed(part,explicit)) return true;
            }
        }
        return false;
    }

    // Consume a bounded introduction only before the single resolved subject. Never discard
    // an arbitrary clause just because a later clause mentions a known field.
    private static final Pattern INTRODUCTION = Pattern.compile(
            "(?:请|麻烦|帮忙|帮我)?(?:我|我们|客户|用户|同事|师傅|工单|记录|电话)?"
            + "(?:想|要|来电|致电|来信|里|中|今天|刚刚|现在)?"
            + "(?:咨询|问|查询|确认|了解|核对|提到|提及|遇到|碰到|反映|反馈|关于)(?:一下)?");

    boolean explicitRequest(String question, String subject, Set<String> fields) {
        int at=question.indexOf(subject);
        if (at<0 || at!=question.lastIndexOf(subject)) return false;
        String prefix=question.substring(0,at).strip();
        String rest=question.substring(at+subject.length());
        if (prefix.isEmpty() || INTRODUCTION.matcher(prefix).matches())
            return fullyNamed(rest,fields);
        // The user can name the fields before the subject too.
        return fullyNamed(prefix+" "+rest,fields);
    }

    // A single match does not prove the rest of the question is covered. Only consume
    // literal field names and grammatical scaffolding; ambiguous gaps require interpretation.
    boolean fullyNamed(String question,Set<String> fields) {
        if (fields.isEmpty()) return false;
        String residue=question;
        var explicit=fields.stream().flatMap(k->names.getOrDefault(k,List.of(k)).stream())
                .filter(s->!s.contains("*")).sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (var term:explicit) residue=residue.replace(term,"");
        residue=residue.replaceAll("请|问|查询|一下|想|了解|确认|同时|分别|关于|核对|是什么|以及|和|的|[\\p{P}\\s]","");
        return residue.isEmpty();
    }

    boolean unsupported(String question) { return OUTSIDE.matcher(question).find() || ACCOUNT_OBSERVATION.matcher(question).find(); }
}
