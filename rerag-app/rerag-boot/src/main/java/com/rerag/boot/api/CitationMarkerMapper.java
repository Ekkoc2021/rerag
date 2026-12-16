package com.rerag.boot.api;

import com.rerag.service.reasoning.Assessment;
import com.rerag.service.retrieval.EvidenceHit;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites the model's opaque evidence markers to public citation numbers. Public numbering follows
 * the returned citation order ({@code 1..K}); the original labels are recovered from the eligible
 * evidence reconstructed from the sufficient assessments, using the same {@code chunkId@version}
 * ordering as generation and verification. Markers are normalised one by one, so full-width forms
 * are handled without changing full-width characters elsewhere in the answer. The original answer
 * is returned unchanged by {@link AnswerResponseMapper} for audit.
 */
final class CitationMarkerMapper {

    private static final Pattern MARKER = Pattern.compile(
            "[\\[［]\\s*[eEｅＥ]\\s*([0-9０-９]+)\\s*[\\]］]");
    private static final Pattern NORMALIZED_MARKER = Pattern.compile(
            "\\[e([0-9]+)\\]", Pattern.CASE_INSENSITIVE);

    private CitationMarkerMapper() {
    }

    static String rewrite(String answer, List<EvidenceHit> citations, List<Assessment> assessments) {
        if (answer == null || answer.isEmpty() || citations.isEmpty()) {
            return answer;
        }
        Map<String, Integer> publicNumberByLabel = publicNumberByLabel(citations, assessments);
        if (publicNumberByLabel.isEmpty()) {
            return answer;
        }
        Matcher matcher = MARKER.matcher(answer);
        StringBuilder rewritten = new StringBuilder(answer.length());
        int last = 0;
        boolean mapped = false;
        while (matcher.find()) {
            String label = normalizedLabel(matcher.group());
            Integer publicNumber = label == null ? null : publicNumberByLabel.get(label);
            if (publicNumber == null) {
                continue;
            }
            rewritten.append(answer, last, matcher.start())
                    .append('[').append(publicNumber).append(']');
            last = matcher.end();
            mapped = true;
        }
        if (!mapped) {
            return answer;
        }
        rewritten.append(answer, last, answer.length());
        return rewritten.toString();
    }

    private static String normalizedLabel(String marker) {
        Matcher normalized = NORMALIZED_MARKER.matcher(
                Normalizer.normalize(marker, Normalizer.Form.NFKC));
        return normalized.matches() ? "e" + normalized.group(1) : null;
    }

    private static Map<String, Integer> publicNumberByLabel(List<EvidenceHit> citations,
                                                            List<Assessment> assessments) {
        Map<String, EvidenceHit> numbered = reconstructNumbering(assessments);
        Map<String, Integer> publicNumberByLabel = new LinkedHashMap<>();
        if (!numbered.isEmpty()) {
            for (int index = 0; index < citations.size(); index++) {
                String label = labelFor(numbered, citations.get(index));
                if (label != null) {
                    publicNumberByLabel.putIfAbsent(label, index + 1);
                }
            }
        }
        if (publicNumberByLabel.isEmpty()) {
            // A custom graph may not expose sufficient assessments. Assume the citations are already
            // in original e1..eK order so the client still receives a deterministic numbering.
            for (int index = 0; index < citations.size(); index++) {
                publicNumberByLabel.put("e" + (index + 1), index + 1);
            }
        }
        return publicNumberByLabel;
    }

    private static Map<String, EvidenceHit> reconstructNumbering(List<Assessment> assessments) {
        Set<String> seen = new LinkedHashSet<>();
        List<EvidenceHit> eligible = new ArrayList<>();
        for (Assessment assessment : assessments) {
            if (assessment instanceof Assessment.Sufficient sufficient) {
                for (EvidenceHit hit : sufficient.supportingEvidence()) {
                    if (seen.add(key(hit))) {
                        eligible.add(hit);
                    }
                }
            }
        }
        eligible.sort(Comparator.comparing(CitationMarkerMapper::key));
        Map<String, EvidenceHit> numbered = new LinkedHashMap<>();
        for (int index = 0; index < eligible.size(); index++) {
            numbered.put("e" + (index + 1), eligible.get(index));
        }
        return numbered;
    }

    private static String labelFor(Map<String, EvidenceHit> numbered, EvidenceHit citation) {
        for (Map.Entry<String, EvidenceHit> entry : numbered.entrySet()) {
            if (entry.getValue().equals(citation)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String key(EvidenceHit hit) {
        return hit.chunkId() + "@" + hit.documentVersion();
    }
}
