package com.rerag.service.config;

import com.rerag.service.reasoning.AnswerGenerator;
import com.rerag.service.reasoning.EvidenceAssessor;
import com.rerag.service.reasoning.QueryPlanner;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the reasoning graph from the configured planner, assessor, retriever and generator. The
 * graph needs all four ports; when the model is not configured the LLM-backed ports are absent and
 * startup fails rather than silently disabling the answer path.
 */
@Configuration(proxyBeanMethods = false)
public class ReasoningWiringConfig {

    @Bean
    @ConditionalOnMissingBean(ReasoningGraph.class)
    public ReasoningGraph reasoningGraph(QueryPlanner planner, EvidenceAssessor assessor,
                                         EvidenceRetriever retriever,
                                         AnswerGenerator answerGenerator) {
        return new ReasoningGraph(planner, assessor,
                new FailureTranslatingEvidenceRetriever(retriever), answerGenerator);
    }

    /**
     * Turns any retrieval backend failure into a typed operational failure while leaving the
     * successful list untouched. The graph deliberately propagates retriever exceptions, so this
     * decorator is the boundary that lets the HTTP layer answer with 503 instead of a refusal.
     */
    private static final class FailureTranslatingEvidenceRetriever implements EvidenceRetriever {

        private final EvidenceRetriever delegate;

        private FailureTranslatingEvidenceRetriever(EvidenceRetriever delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<EvidenceHit> search(EvidenceQuery query) {
            try {
                return delegate.search(query);
            } catch (RetrievalUnavailableException failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new RetrievalUnavailableException("Evidence retrieval failed", failure);
            }
        }
    }
}
