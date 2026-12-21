package com.rerag.service.conversation;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic keyword extraction and ranking shared by the in-memory and JDBC stores. Query
 * keywords are derived from letter/digit runs (with CJK bigrams for longer runs); LIKE wildcards
 * are escaped with {@code !} so callers can bind the patterns as parameters safely.
 */
public final class ConversationSearch {

    private static final int MAX_KEYWORDS = 24;
    private static final Set<String> STOP_WORDS = Set.of(
            "怎么", "什么", "多少", "哪个", "这个", "那个", "之前", "刚才", "我的", "请问",
            "一下", "可以", "是否", "已经", "还是", "然后", "就是", "不是", "没有", "一个",
            "我们", "你们", "他们", "现在", "这里", "那里", "如何", "为何", "哪些", "其中");
    private static final List<String> ASCII_STOP_WORDS = List.of(
            "the", "and", "how", "what", "is", "are", "a", "an", "of", "to", "for", "in");

    private ConversationSearch() {
    }

    /** Extracts bounded, de-duplicated, lower-case search keywords from a question. */
    public static List<String> keywords(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC);
        List<String> runs = splitRuns(normalized);
        LinkedHashSet<String> keywords = new LinkedHashSet<>();
        List<String> bigrams = new ArrayList<>();
        for (String run : runs) {
            if (isAsciiAlphanumeric(run)) {
                String lower = run.toLowerCase(Locale.ROOT);
                if (!ASCII_STOP_WORDS.contains(lower)) {
                    addBounded(keywords, lower);
                }
            } else {
                List<Integer> points = run.codePoints().boxed().toList();
                if (points.size() == 1) {
                    addBounded(keywords, run.toLowerCase(Locale.ROOT));
                } else {
                    for (int index = 0; index + 1 < points.size(); index++) {
                        String bigram = new String(Character.toChars(points.get(index)))
                                + new String(Character.toChars(points.get(index + 1)));
                        if (!STOP_WORDS.contains(bigram)) {
                            bigrams.add(bigram.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        for (String bigram : bigrams) {
            addBounded(keywords, bigram);
        }
        if (keywords.isEmpty()) {
            String fallback = normalized.strip().toLowerCase(Locale.ROOT);
            if (!fallback.isEmpty()) {
                addBounded(keywords, fallback);
            }
        }
        return List.copyOf(keywords);
    }

    /** Escapes LIKE wildcards with {@code !} and wraps the keyword in leading/trailing {@code %}. */
    public static String likePattern(String keyword) {
        String escaped = keyword.toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    /** Candidate content matches when it contains at least one keyword (case-insensitive). */
    public static boolean matches(String content, List<String> keywords) {
        if (content == null || keywords.isEmpty()) {
            return false;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** Number of distinct keywords contained in the content. */
    public static int score(String content, List<String> keywords) {
        if (content == null) {
            return 0;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                score++;
            }
        }
        return score;
    }

    /** Ranks matching messages by keyword score then sequence (newest first), bounded by limit. */
    public static List<ConversationMessage> rankMatches(List<ConversationMessage> candidates,
                                                        List<String> keywords, int limit) {
        if (limit <= 0 || keywords.isEmpty()) {
            return List.of();
        }
        record Scored(ConversationMessage message, int score) {
        }
        return candidates.stream()
                .filter(message -> message.content() != null && !message.content().isBlank())
                .map(message -> new Scored(message, score(message.content(), keywords)))
                .filter(scored -> scored.score() > 0)
                .sorted(Comparator.comparingInt(Scored::score).reversed()
                        .thenComparing(Comparator.comparingLong(
                                (Scored scored) -> scored.message().seq()).reversed()))
                .limit(limit)
                .map(Scored::message)
                .toList();
    }

    private static List<String> splitRuns(String value) {
        List<String> runs = new ArrayList<>();
        StringBuilder ascii = new StringBuilder();
        StringBuilder other = new StringBuilder();
        value.codePoints().forEach(codePoint -> {
            boolean asciiAlnum = codePoint < 128 && Character.isLetterOrDigit(codePoint);
            boolean cjk = isCjk(codePoint);
            if (asciiAlnum) {
                flush(other, runs);
                ascii.appendCodePoint(codePoint);
            } else if (cjk) {
                flush(ascii, runs);
                other.appendCodePoint(codePoint);
            } else {
                flush(ascii, runs);
                flush(other, runs);
            }
        });
        flush(ascii, runs);
        flush(other, runs);
        return runs;
    }

    private static void flush(StringBuilder buffer, List<String> runs) {
        if (buffer.length() > 0) {
            runs.add(buffer.toString());
            buffer.setLength(0);
        }
    }

    private static boolean isAsciiAlphanumeric(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current >= 128 || !Character.isLetterOrDigit(current)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }

    private static void addBounded(Set<String> keywords, String keyword) {
        if (keywords.size() >= MAX_KEYWORDS || keyword.isEmpty()) {
            return;
        }
        keywords.add(keyword);
    }
}
