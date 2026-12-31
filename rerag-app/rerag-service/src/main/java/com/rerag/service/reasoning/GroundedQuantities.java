package com.rerag.service.reasoning;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local equivalences for an already verified, contiguous quote. Never compare numbers
 * across citations. No rounding, unit conversion or inference about a new deadline.
 */
final class GroundedQuantities {
    private static final String DIGITS = "零一二三四五六七八九";
    private static final String NUMERALS = DIGITS + "〇两十百千万亿壹贰叁肆伍陆柒捌玖拾佰仟萬億廿卅";
    private static final Pattern AMOUNT = Pattern.compile(
            "(?<![" + NUMERALS + "0-9A-Za-z.+负点第-])(?<![0-9][,，])"
            + "([" + NUMERALS + "]+|[0-9]{1,4})\\s*"
            + "(工作日|人民币|日元|美元|欧元|英镑|小时|分钟|个月|公里|厘米|千米|毫秒|"
            + "MBPS|KBPS|GB|MB|KB|TB|元|天|日|月|年|周|次|个|条|份|秒|人|台|张|单|米|对)"
            + "(?![A-Za-z0-9])");
    private static final Pattern RATE = Pattern.compile(
            "(?<![" + NUMERALS + "0-9第点负])(?:每一?|单|一)(天|日|周|月|年)"
            + "(?!内|后|前|半|以上|以下|期限|之内|之前|之后|完成|到期|生效|时限|到账)");
    private static final Pattern EXPLICIT_RATE = Pattern.compile("(?:每|单)(天|日|周|月|年)");
    private static final Pattern LIMIT = Pattern.compile("最多|最高|上限|限额|额度|限用|累计|封顶");
    private static final Pattern WHOLE = Pattern.compile("0|[1-9][0-9]{0,3}");

    private GroundedQuantities() {}

    private record Amount(String value, String unit) {}

    static String mask(String explanation, String literal) {
        String scoped = maskRates(explanation, literal);
        var amounts = new HashSet<Amount>();
        var matcher = AMOUNT.matcher(literal);
        while (matcher.find()) amounts.add(key(matcher));
        return AMOUNT.matcher(scoped).replaceAll(token -> {
            // Existing Arabic numbers are checked by the general verifier. Only bridge to
            // Chinese notation when it is the source's representation of this same amount.
            boolean supported = amounts.contains(key(token));
            if (WHOLE.matcher(token.group(1)).matches() && literal.contains(token.group()))
                return Matcher.quoteReplacement(token.group());
            return supported ? "所引数量" : Matcher.quoteReplacement(token.group());
        });
    }

    // Do not let an unknown Chinese amount evade the general verifier through a unit
    // specific to a business manual (for example devices or metres).
    static boolean unverified(String text) {
        var tokens = AMOUNT.matcher(text);
        while (tokens.find()) {
            if (tokens.group().equals("一次") && text.startsWith("性", tokens.end())) continue;
            if (!WHOLE.matcher(tokens.group(1)).matches()) return true;
        }
        return false;
    }

    private static Amount key(java.util.regex.MatchResult token) {
        return new Amount(canonical(token.group(1)), token.group(2));
    }

    static boolean differentPeriod(String explanation, String literal) {
        var declared = EXPLICIT_RATE.matcher(literal);
        var periods = new HashSet<String>();
        while (declared.find()) periods.add(period(declared.group(1)));
        if (periods.isEmpty()) return false;
        var repeated = EXPLICIT_RATE.matcher(explanation);
        while (repeated.find()) {
            if (!periods.contains(period(repeated.group(1)))) return true;
        }
        return false;
    }

    private static String maskRates(String explanation, String literal) {
        if (!LIMIT.matcher(literal).find() || !LIMIT.matcher(explanation).find()) return explanation;
        Set<String> periods = new HashSet<>();
        var rate = RATE.matcher(literal);
        while (rate.find()) {
            if (rate.group().startsWith("每") || rate.group().startsWith("单"))
                periods.add(period(rate.group(1)));
        }
        return RATE.matcher(explanation).replaceAll(match -> {
            String rest = explanation.substring(match.end());
            // Only a nearby quota in the same clause can turn "one day" into "per day".
            var limit = LIMIT.matcher(rest);
            if (periods.contains(period(match.group(1))) && limit.find() && limit.start() <= 10
                    && rest.substring(0,limit.start()).matches("[\\p{IsHan}]*"))
                return "所引周期";
            return Matcher.quoteReplacement(match.group());
        });
    }

    private static String period(String unit) {
        return unit.equals("天") ? "日" : unit;
    }

    /** Accept canonical Chinese integers up to 9999. Irregular forms require literal equality. */
    static String canonical(String raw) {
        if (WHOLE.matcher(raw).matches()) return raw;
        if (raw.contains("两") && !raw.equals("两") && !raw.matches("两[百千].*")) return raw;
        String text = raw.replace('两','二');
        if (text.length() > 7) return raw;
        int total = 0, digit = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int place = switch (c) {
                case '千' -> 1000;
                case '百' -> 100;
                case '十' -> 10;
                default -> 0;
            };
            if (place > 0) {
                total += (digit == 0 ? 1 : digit) * place;
                digit = 0;
            } else {
                digit = DIGITS.indexOf(c);
                if (digit < 0) return raw;
            }
        }
        int value = total + digit;
        return value < 10000 && spell(value).equals(text) ? Integer.toString(value) : raw;
    }

    private static String spell(int value) {
        if (value == 0) return "零";
        StringBuilder result = new StringBuilder();
        boolean gap = false;
        for (int power = 3, place = 1000; power >= 0; power--, place /= 10) {
            int digit = value / place % 10;
            if (digit == 0) {
                gap = !result.isEmpty();
                continue;
            }
            if (gap) result.append('零');
            gap = false;
            if (power != 1 || digit != 1 || !result.isEmpty()) result.append(DIGITS.charAt(digit));
            if (power > 0) result.append(" 十百千".charAt(power));
        }
        return result.toString();
    }
}
