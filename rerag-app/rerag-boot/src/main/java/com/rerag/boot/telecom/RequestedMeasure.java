package com.rerag.boot.telecom;

import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Detect explicit contradictions between the dimension requested and the amounts in
 * this fragment's evidence. This is a veto, never a way to infer or manufacture a value.
 */
enum RequestedMeasure {
    DURATION, MONEY, EVENTS, ITEMS, LENGTH, VOLUME;

    private static final String UNIT =
            "(工作日|个月|分钟|小时|毫秒|天|日|周|月|年|秒|元|次|笔|通|台|个|张|份|件|条|单|公里|厘米|米|GB|MB|TB)";
    private static final Pattern QUESTION = Pattern.compile("(?:多少|几)" + UNIT, Pattern.CASE_INSENSITIVE);
    private static final Pattern VALUE = Pattern.compile(
            "[0-9零〇一二两三四五六七八九十百千万亿]+\\s*" + UNIT, Pattern.CASE_INSENSITIVE);

    static boolean contradicts(String fragment, List<String> statements) {
        var asked = units(QUESTION, fragment);
        if (asked.isEmpty()) return false;
        var available = EnumSet.noneOf(RequestedMeasure.class);
        for (var statement : statements) available.addAll(units(VALUE, statement));
        // Qualitative statements such as "valid until month-end" have no numeric unit.
        return !available.isEmpty() && !available.containsAll(asked);
    }

    private static EnumSet<RequestedMeasure> units(Pattern pattern, String text) {
        var result = EnumSet.noneOf(RequestedMeasure.class);
        var matcher = pattern.matcher(text);
        while (matcher.find()) {
            String unit = matcher.group(1);
            // "几个小时" is a duration, "几个月" is matched as one token.
            if ("个".equals(unit) && text.startsWith("小时", matcher.end())) unit = "小时";
            result.add(switch (unit.toUpperCase(java.util.Locale.ROOT)) {
                case "工作日", "个月", "分钟", "小时", "毫秒", "天", "日", "周", "月", "年", "秒" -> DURATION;
                case "元" -> MONEY;
                case "次", "笔", "通" -> EVENTS;
                case "公里", "厘米", "米" -> LENGTH;
                case "GB", "MB", "TB" -> VOLUME;
                default -> ITEMS;
            });
        }
        return result;
    }
}
