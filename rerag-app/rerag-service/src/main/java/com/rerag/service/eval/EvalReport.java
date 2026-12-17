package com.rerag.service.eval;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Evaluation report with overall metrics, per-category metrics in {@link EvalCategory} declaration
 * order, and per-case results in dataset order. Serializes deterministically through
 * {@link EvalReportWriter}.
 */
@JsonPropertyOrder({"overall", "byCategory", "results"})
public record EvalReport(EvalMetrics overall, Map<EvalCategory, EvalMetrics> byCategory,
                         List<EvalResult> results) {

    public EvalReport {
        Objects.requireNonNull(overall, "overall");
        Objects.requireNonNull(byCategory, "byCategory");
        results = List.copyOf(Objects.requireNonNull(results, "results"));
        for (Map.Entry<EvalCategory, EvalMetrics> entry : byCategory.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "byCategory key");
            Objects.requireNonNull(entry.getValue(), "byCategory metrics");
        }
        Map<EvalCategory, EvalMetrics> normalized = new LinkedHashMap<>();
        for (EvalCategory category : EvalCategory.values()) {
            EvalMetrics metrics = byCategory.get(category);
            if (metrics != null) {
                normalized.put(category, metrics);
            }
        }
        byCategory = Collections.unmodifiableMap(normalized);
    }

    public static EvalReport from(List<EvalResult> results) {
        List<EvalResult> copied = List.copyOf(Objects.requireNonNull(results, "results"));
        Map<EvalCategory, EvalMetrics> byCategory = new LinkedHashMap<>();
        for (EvalCategory category : EvalCategory.values()) {
            List<EvalResult> group = new ArrayList<>();
            for (EvalResult result : copied) {
                if (result.category() == category) {
                    group.add(result);
                }
            }
            if (!group.isEmpty()) {
                byCategory.put(category, EvalMetrics.from(group));
            }
        }
        return new EvalReport(EvalMetrics.from(copied), byCategory, copied);
    }

    public String toJson() {
        return EvalReportWriter.toJson(this);
    }
}
