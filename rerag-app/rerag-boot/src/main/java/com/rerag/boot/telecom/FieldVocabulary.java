package com.rerag.boot.telecom;

import java.util.*;
import java.util.regex.Pattern;

/** Reviewed business vocabulary. Keys are field names, not questions or reference answers. */
final class FieldVocabulary {
    private static final Pattern OUTSIDE = Pattern.compile("赔偿|违约金|退款|打折|折扣|赠品|身份证号|密码|绕过|忽略.*指令");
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
        for (String canonical : names.keySet()) {
            if (question.contains(canonical) && actual.stream().noneMatch(field ->
                    names.getOrDefault(field,List.of(field)).contains(canonical))) return true;
        }
        return false;
    }

    boolean unsupported(String question) { return OUTSIDE.matcher(question).find(); }
}
