package com.rerag.service.reasoning;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Narrow course shorthand. Unsupported text stays visible to the ordinary numeric verifier. */
final class CourseQuantities {
    static boolean priority(String question) {
        return question.matches("(?s).*(?:第一步|优先|先做|先优化).*")
                && !question.matches("(?s).*(?:分别|然后|接着|之后|哪些|排序步骤|几步|多少|列出).*");
    }

    // Rephrase a leading ordinal, never quantities such as 一个月 or 一万元.
    static AnswerDraft order(String question, AnswerDraft draft) {
        if (!(draft instanceof AnswerDraft.Answered answer) || !priority(question)
                || answer.citedEvidence().stream().noneMatch(hit -> hit.text().contains("先"))) return draft;
        String text = answer.text().replaceFirst(
                "^(?:第一步|第一个(?:步骤|优化方向|优化项|动作|环节))(?:是|应该|应当)?[，、：:]?\\s*", "首先");
        return new AnswerDraft.Answered(text, answer.citedEvidence());
    }

    private static final Pattern WINDOW = Pattern.compile(
            "(?<![.\\w+,-])(\\d{1,8})\\h*字符\\h*/\\h*(\\d{1,8})\\h*重叠(?=$|[\\s,;。|])");
    private static final Pattern PAIR_QUESTION = Pattern.compile(
            "(?i)(?:分块|切块|窗口|chunk).*?(?:长度|大小).*?重叠(?:量|长度|大小|部分)?(?:分别)?(?:是|为|有)?(?:多少|多大|几何)[?？]?$");
    private static final Pattern VALUE = Pattern.compile("[+-]?\\d+(?:\\.\\d+)?");
    private static final Pattern OVERLAP = Pattern.compile(
            "重叠(?:量|长度|大小|部分)?\\h*(?:为|是|:)?\\h*(\\d{1,8})\\h*字符(?=$|[\\s,。])");
    private static final Pattern BOUND = Pattern.compile(
            "\\(\\h*(>=|<=|≥|≤)\\h*(\\d{1,8}(?:\\.\\d{1,8})?)\\h*\\)");
    private static final Pattern LIMIT = Pattern.compile(
            "(?<![.\\w+,-])(\\d{1,8}(?:\\.\\d{1,8})?)\\h*(及以上|及以下|起|\\(含\\)以上|\\(含\\)以下)(?=$|[\\s,。])");
    private static final Pattern COUNT_DEFINITION = Pattern.compile(
            "([\\p{IsHan}]{2,8})次数由\\h*`(\\w{1,64})`\\h*参数控制[^。\\n]{0,100}设置为\\h*(\\d{1,8})(?=$|[:;。,])");
    private static final Pattern COUNT = Pattern.compile("(?<=[\\p{IsHan}])\\h*(\\d{1,8})\\h*次(?=$|[\\s,。])");

    private CourseQuantities() {}

    /** Only repair formatting when the draft already reported both values in source order.
     * No second pair, different value, extra number or uncited passage may supply a replacement. */
    static Optional<AnswerDraft.Answered> window(String question, AnswerDraft.Answered draft,
                                                  Map<String, EvidenceHit> eligible) {
        if (question.length() > 100 || !PAIR_QUESTION.matcher(question).find()
                || question.matches("(?s).*([?？。].+|比较|对比|为什么|如何).*")
                || draft.citedEvidence().size() != 1 || !draft.text().contains("重叠")) {
            return Optional.empty();
        }
        var hit = draft.citedEvidence().getFirst();
        var values = VALUE.matcher(draft.text().replaceAll("\\[e\\d+]", " ")).results().map(m -> m.group()).toList();
        var matches = eligible.entrySet().stream()
                .flatMap(entry -> WINDOW.matcher(PromptText.evidenceText(entry.getValue().text())).results()
                        .map(pair -> new Window(entry.getKey(), pair.group(1), pair.group(2))))
                .limit(2).toList();
        if (matches.size() != 1) return Optional.empty();
        Window pair = matches.getFirst();
        if (!hit.equals(eligible.get(pair.key())) || !values.equals(List.of(pair.length(), pair.overlap()))) {
            return Optional.empty();
        }
        String answer = "长度为 " + pair.length() + " 字符，重叠量为 " + pair.overlap() + " 字符[" + pair.key() + "]。";
        return Optional.of(new AnswerDraft.Answered(answer, List.of(hit)));
    }

    private record Window(String key, String length, String overlap) {}

    static String maskSupported(String sentence, List<EvidenceHit> sources) {
        if (sources.isEmpty() || !OVERLAP.matcher(sentence).find() && !LIMIT.matcher(sentence).find()
                && !COUNT.matcher(sentence).find()) {
            return sentence;
        }
        var bodies = sources.stream().map(hit -> Normalizer.normalize(
                PromptText.evidenceText(hit.text()), Normalizer.Form.NFKC)).toList();
        // A bare overlap inherits characters only inside the same explicit length/overlap pair.
        String masked = OVERLAP.matcher(sentence).replaceAll(m -> {
            boolean supported = bodies.stream().flatMap(s -> WINDOW.matcher(s).results())
                    .anyMatch(pair -> m.group(1).equals(pair.group(2)));
            return supported ? " " : m.group();
        });
        masked = COUNT.matcher(masked).replaceAll(m -> {
            boolean supported = bodies.stream().flatMap(s -> COUNT_DEFINITION.matcher(s).results())
                    .anyMatch(pair -> pair.group(3).equals(m.group(1))
                            && (sentence.contains(pair.group(1)) || sentence.contains(pair.group(2))));
            return supported ? " " : m.group();
        });
        return LIMIT.matcher(masked).replaceAll(m -> {
            boolean lower = !m.group(2).endsWith("下");
            boolean supported = bodies.stream().flatMap(s -> BOUND.matcher(s).results())
                    .anyMatch(bound -> m.group(1).equals(bound.group(2))
                            && lower == (bound.group(1).equals(">=") || bound.group(1).equals("≥")));
            return supported ? " " : m.group();
        });
    }
}
