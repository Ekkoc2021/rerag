package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pre-retrieval gate. Contract, compensation, complaint and personal-data questions are escalated
 * without spending a retrieval round. This deterministic check is the narrow first version; a
 * semantic classifier can replace it behind the same state transition later. Keyword matching is
 * a known limitation and can produce false positives, for example a tariff question that merely
 * mentions a contract.
 */
final class AnalyzeNode implements NodeAction {

    private static final List<String> OUT_OF_SCOPE_MARKERS = List.of(
            "contract", "compensation", "complaint", "personal information", "lawsuit",
            "合同", "赔偿", "投诉", "个人信息");

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String question = state.value(ReasoningStateKeys.QUESTION, "").toLowerCase(Locale.ROOT);
        boolean escalated = OUT_OF_SCOPE_MARKERS.stream().anyMatch(question::contains);
        return Map.of(ReasoningStateKeys.ESCALATED, escalated);
    }
}
