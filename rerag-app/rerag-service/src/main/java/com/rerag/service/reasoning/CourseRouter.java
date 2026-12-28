package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Fast path for a single explicit source in the server's course outline. */
final class CourseRouter {
    private static final Pattern STAGE = Pattern.compile(
            "(?i)stage\\s*(\\d{1,2})(?!\\d)|第([一二三四五六七八九])阶段|实战([一二三四五六七八九])");
    private static final Pattern MIXED = Pattern.compile(
            "对照|对比|结合|各自|跨章|分别说明|第[一二三四五六七八九十0-9]+章|[?？。]\\s*\\S");
    private static final Pattern IMPLEMENTATION = Pattern.compile("(?i)Java|实战|实现代码|示例包");
    private static final Pattern CONFIG = Pattern.compile("(?i)ya?ml|配置文件");
    private static final Pattern DESIGN = Pattern.compile("设计|方案");
    private static final Pattern TITLE = Pattern.compile("[\\p{IsHan}]{2,12}(?:篇|概述|题库|模板|指引)");
    private record Entry(String id, String description, int stage, List<String> titles, List<String> topics) {}
    private final List<Entry> entries;

    CourseRouter(String outline) {
        entries = outline.lines().map(line -> {
            String[] fields = line.split(" ", 2);
            String description = fields.length == 2 ? fields[1] : "";
            var titles = TITLE.matcher(description).results().map(m -> m.group()).toList();
            var topics = Arrays.stream(description.split("[，、与和]"))
                    .filter(term -> term.matches("[\\p{IsHan}]{4,16}")).toList();
            return new Entry(fields[0], description, stage(description), titles, topics);
        }).toList();
    }

    Optional<SubQuestion> direct(String question, RequestScope scope) {
        if (!scope.courseOnly() || question.length() > 100 || MIXED.matcher(question).find()) {
            return Optional.empty();
        }
        int stage = stage(question);
        if (stage < 0) return Optional.empty();
        boolean implementation = IMPLEMENTATION.matcher(question).find();
        boolean config = CONFIG.matcher(question).find() || CourseConfigValue.requested(question);
        boolean hasConfigSource = entries.stream().anyMatch(e -> e.stage() == stage && e.description().contains("配置"));
        boolean design = DESIGN.matcher(question).find() || config && !hasConfigSource && !implementation;
        if (design && implementation) return Optional.empty();
        List<Entry> matches = new ArrayList<>();
        // Prefer the longest explicit title ("高级架构篇" also contains "架构篇").
        var titles = entries.stream().flatMap(e -> e.titles().stream()).filter(question::contains).toList();
        String longest = titles.stream().max(Comparator.comparingInt(String::length)).orElse("");
        if (titles.stream().anyMatch(t -> !longest.contains(t))) return Optional.empty();
        for (Entry entry : entries) {
            if (!longest.isEmpty()) {
                if (entry.titles().contains(longest)
                        && (stage == 0 || entry.stage() == stage)) matches.add(entry);
            } else if (stage == 0 && implementation && IMPLEMENTATION.matcher(entry.description()).find()
                    && entry.topics().stream().anyMatch(question::contains)) {
                matches.add(entry);
            } else if (stage > 0 && entry.stage() == stage) {
                String description = entry.description();
                boolean example = IMPLEMENTATION.matcher(description).find();
                if (implementation && example
                        || design && !example && DESIGN.matcher(description).find()
                        || config && !implementation && !design && description.contains("配置")) {
                    matches.add(entry);
                }
            }
        }
        if (matches.size() != 1) return Optional.empty();
        var search = new EvidenceQuery.Request(question, scope.dimensions(), scope.asOf(), 8);
        return Optional.of(new SubQuestion("source", question, search, matches.getFirst().id()));
    }

    /** Zero means unspecified. Multiple stage mentions require normal planning. */
    private static int stage(String value) {
        var matcher = STAGE.matcher(value);
        if (!matcher.find()) return 0;
        int number = matcher.group(1) != null ? Integer.parseInt(matcher.group(1))
                : "一二三四五六七八九".indexOf(matcher.group(2) != null ? matcher.group(2) : matcher.group(3)) + 1;
        return matcher.find() ? -1 : number;
    }
}
