package com.rerag.service.reasoning.testsupport;

import com.rerag.service.reasoning.QueryPlanner;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.reasoning.SubQuestion;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Test double: returns one pre-scripted plan per call and records what the graph supplied and
 * which sub-questions were planned. Production must never depend on this class.
 */
public final class ScriptedQueryPlannerTestDouble implements QueryPlanner {

    private final Deque<List<SubQuestion>> plans;
    private final List<String> questions = new ArrayList<>();
    private final List<RequestScope> scopes = new ArrayList<>();
    private final List<List<EvidenceQuery.Request>> supplementalByCall = new ArrayList<>();
    private final List<List<SubQuestion>> returnedPlans = new ArrayList<>();

    @SafeVarargs
    public ScriptedQueryPlannerTestDouble(List<SubQuestion>... plans) {
        this.plans = new ArrayDeque<>(List.of(plans));
    }

    @Override
    public List<SubQuestion> plan(String question, RequestScope scope,
                                  List<EvidenceQuery.Request> supplementalCriteria) {
        questions.add(question);
        scopes.add(scope);
        supplementalByCall.add(List.copyOf(supplementalCriteria));
        if (plans.isEmpty()) {
            throw new IllegalStateException("Unexpected query planning call " + questions.size());
        }
        List<SubQuestion> planned = List.copyOf(plans.removeFirst());
        returnedPlans.add(planned);
        return planned;
    }

    public int callCount() {
        return questions.size();
    }

    public List<EvidenceQuery.Request> supplementalCriteriaOnCall(int callNumber) {
        return supplementalByCall.get(callNumber - 1);
    }

    public List<SubQuestion> planOnCall(int callNumber) {
        return returnedPlans.get(callNumber - 1);
    }

    public List<String> subQuestionIdsOnCall(int callNumber) {
        return planOnCall(callNumber).stream().map(SubQuestion::id).toList();
    }

    public List<RequestScope> scopes() {
        return List.copyOf(scopes);
    }
}
