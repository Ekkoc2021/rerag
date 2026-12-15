package com.rerag.service.reasoning.testsupport;

import com.rerag.service.reasoning.AnswerDraft;
import com.rerag.service.reasoning.AnswerGenerator;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Test double: returns one pre-scripted answer draft per call, or throws a scripted failure.
 * It records the question and eligible evidence it saw so tests can prove the generator received
 * only the evidence that passed reflection. Production must never depend on this class.
 */
public final class ScriptedAnswerGeneratorTestDouble implements AnswerGenerator {

    private final Deque<Object> responses = new ArrayDeque<>();
    private final List<String> questions = new ArrayList<>();
    private final List<List<EvidenceHit>> evidenceByCall = new ArrayList<>();

    public ScriptedAnswerGeneratorTestDouble(AnswerDraft... drafts) {
        responses.addAll(List.of(drafts));
    }

    public static ScriptedAnswerGeneratorTestDouble failingWith(RuntimeException failure) {
        ScriptedAnswerGeneratorTestDouble generator = new ScriptedAnswerGeneratorTestDouble();
        generator.responses.add(Objects.requireNonNull(failure, "failure"));
        return generator;
    }

    @Override
    public AnswerDraft generate(String question, List<EvidenceHit> evidence) {
        questions.add(question);
        evidenceByCall.add(List.copyOf(evidence));
        Object next = responses.pollFirst();
        if (next == null) {
            throw new IllegalStateException("Unexpected answer generation call " + questions.size());
        }
        if (next instanceof RuntimeException failure) {
            throw failure;
        }
        return (AnswerDraft) next;
    }

    public int callCount() {
        return questions.size();
    }

    public List<EvidenceHit> evidenceOnCall(int callNumber) {
        return evidenceByCall.get(callNumber - 1);
    }
}
