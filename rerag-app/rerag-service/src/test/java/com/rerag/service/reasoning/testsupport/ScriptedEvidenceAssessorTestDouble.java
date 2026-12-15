package com.rerag.service.reasoning.testsupport;

import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.EvidenceAssessor;
import com.rerag.service.reasoning.SubQuestion;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Test double: returns a pre-scripted assessment, either in call order or keyed by sub-question
 * ID. It records the sub-question and evidence it saw so tests can prove there was no mix-up.
 * Production must never depend on this class.
 */
public final class ScriptedEvidenceAssessorTestDouble implements EvidenceAssessor {

    private final Deque<Assessment> ordered = new ArrayDeque<>();
    private final Map<String, Deque<Assessment>> bySubQuestion = new LinkedHashMap<>();
    private final List<SubQuestion> subQuestions = new ArrayList<>();
    private final List<List<EvidenceHit>> evidenceByCall = new ArrayList<>();

    public ScriptedEvidenceAssessorTestDouble(Assessment... assessments) {
        ordered.addAll(List.of(assessments));
    }

    public ScriptedEvidenceAssessorTestDouble(Map<String, List<Assessment>> bySubQuestion) {
        bySubQuestion.forEach((id, assessments) ->
                this.bySubQuestion.put(id, new ArrayDeque<>(assessments)));
    }

    @Override
    public Assessment assess(SubQuestion subQuestion, List<EvidenceHit> evidence) {
        subQuestions.add(subQuestion);
        evidenceByCall.add(List.copyOf(evidence));
        if (!bySubQuestion.isEmpty()) {
            Deque<Assessment> scripted = bySubQuestion.get(subQuestion.id());
            if (scripted == null || scripted.isEmpty()) {
                throw new IllegalStateException(
                        "No keyed assessment for sub-question " + subQuestion.id());
            }
            return scripted.removeFirst();
        }
        if (ordered.isEmpty()) {
            throw new IllegalStateException("Unexpected assessment call " + evidenceByCall.size());
        }
        return ordered.removeFirst();
    }

    public int callCount() {
        return evidenceByCall.size();
    }

    public List<EvidenceHit> evidenceOnCall(int callNumber) {
        return evidenceByCall.get(callNumber - 1);
    }

    public SubQuestion subQuestionOnCall(int callNumber) {
        return subQuestions.get(callNumber - 1);
    }

    public List<String> subQuestionIds() {
        return subQuestions.stream().map(SubQuestion::id).toList();
    }
}
