package com.rerag.service.reasoning;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** Pair examples with their definitions, using only literal facts in the current retrieval. */
final class CourseReferences {
    private static final Pattern SEQUENCE = Pattern.compile(
            "决策[:：]\\h*([^;；\\n]{2,30})[;；]\\h*方案[:：]\\h*([\\w\\p{IsHan}-]{2,30})\\h*→\\h*([\\w\\p{IsHan}-]{2,30})\\h*[;；]");
    private static final Pattern DATA_FILE = Pattern.compile(
            "(?<![\\w.-])([\\w.-]{2,80}\\.(?:jsonl?|csv))`?\\h*(?:包含|共|共有)\\h*(\\d{1,8})\\h*(条|行|项)");
    private static final Pattern FILE_SUMMARY = Pattern.compile(
            "(?<![\\w.-])([\\w-]{2,80}\\.(?:jsonl?|csv))\\h*[(（]\\h*\\d{1,8}\\h*(条|行|项)\\h*[)）]");
    private static final Pattern CALL = Pattern.compile(
            "`([a-zA-Z][\\w]{1,48}\\(\\d{1,8}(?:,\\h*\\d{1,8})?\\))`");
    private static final Pattern PARAMETER = Pattern.compile(
            "`([a-zA-Z]\\w{1,64})`\\h*参数控制[^。\\n]{0,100}设置为\\h*(\\d{1,8})(?![.\\d])");
    private static final Pattern ARGUMENT = Pattern.compile("\\d+");
    private static final Pattern NEGATED = Pattern.compile("弃用|废弃|反例|错误示范|不再使用|禁止使用");

    private CourseReferences() {}

    static boolean hasPairedCalls(List<EvidenceHit> hits) {
        return hits.stream().anyMatch(hit -> CALL.matcher(PromptText.evidenceText(hit.text()))
                .results().map(m -> m.group(1)).distinct().limit(2).count() == 2);
    }

    /** A log may be the only hit. Search for the file definition without sending a guessed count. */
    static Optional<String> missingFile(List<EvidenceHit> hits) {
        for (var hit : hits.stream().limit(3).toList()) {
            var file = FILE_SUMMARY.matcher(PromptText.evidenceText(hit.text()));
            if (file.find() && definition(hit, hits, null).isEmpty()) {
                return Optional.of(file.group(1) + " 包含多少" + file.group(2) + "数据");
            }
        }
        return Optional.empty();
    }

    static List<EvidenceHit> includeDefinitions(List<EvidenceHit> selected, List<EvidenceHit> retrieved) {
        var enriched = new LinkedHashSet<>(selected);
        for (EvidenceHit example : selected) {
            definition(example, retrieved, null).ifPresent(enriched::add);
        }
        return List.copyOf(enriched);
    }

    /** Ambiguous definitions are left for the model. A claim must mention the shared fact. */
    static Optional<EvidenceHit> definition(EvidenceHit example, List<EvidenceHit> candidates, String claim) {
        String text = PromptText.evidenceText(example.text());
        var matches = candidates.stream().filter(hit -> sameSource(example, hit))
                .filter(hit -> confirms(PromptText.evidenceText(hit.text()), text, claim))
                .distinct().limit(2).toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    private static boolean sameSource(EvidenceHit example, EvidenceHit candidate) {
        int delimiter = example.chunkId().indexOf(':');
        return delimiter > 0 && !candidate.chunkId().equals(example.chunkId())
                && candidate.chunkId().startsWith(example.chunkId().substring(0, delimiter + 1))
                && example.documentVersion() == candidate.documentVersion()
                && example.trust() == candidate.trust()
                && example.dimensions().equals(candidate.dimensions())
                && Objects.equals(example.validFrom(), candidate.validFrom())
                && Objects.equals(example.validUntil(), candidate.validUntil());
    }

    private static boolean confirms(String definition, String example, String claim) {
        if (NEGATED.matcher(definition).find() || NEGATED.matcher(example).find()) return false;
        var order = SEQUENCE.matcher(definition);
        if (order.find() && example.contains(order.group(1).strip())) {
            int first = example.indexOf(order.group(2));
            return first >= 0 && example.indexOf(order.group(3), first + order.group(2).length()) >= 0
                    && (claim == null || claim.contains(order.group(2)) || claim.contains(order.group(3)));
        }
        var file = DATA_FILE.matcher(definition);
        if (file.find()) {
            var count = Pattern.compile("(?<![\\d.,+-])" + file.group(2) + "\\h*" + file.group(3));
            return Pattern.compile("(?<![\\w.-])" + Pattern.quote(file.group(1)) + "(?![\\w.-])").matcher(example).find()
                    && count.matcher(example).find() && (claim == null || count.matcher(claim).find());
        }
        var parameter = PARAMETER.matcher(definition);
        if (parameter.find()) {
            String name = parameter.group(1);
            String value = parameter.group(2);
            return Pattern.compile("(?<!\\w)" + name + "\\h*[:=]\\h*" + value + "(?![.\\w])").matcher(example).find()
                    && (claim == null || claim.contains(name) && containsNumber(claim, value));
        }
        var calls = CALL.matcher(definition).results().map(m -> m.group(1)).distinct().toList();
        return calls.size() >= 2 && calls.stream().allMatch(example::contains)
                && (claim == null || calls.stream().anyMatch(claim::contains)
                || calls.stream().flatMap(call -> ARGUMENT.matcher(call).results())
                        .anyMatch(number -> !number.group().equals("0") && containsNumber(claim, number.group())));
    }

    private static boolean containsNumber(String claim, String value) {
        return Pattern.compile("(?<![.\\d+-])" + value + "(?![.\\d])").matcher(claim).find();
    }
}
