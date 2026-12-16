package com.rerag.service.config;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceRetriever;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the startup check that both retrieval ports belong to the same source. */
@Configuration(proxyBeanMethods = false)
public class RetrievalConsistencyConfig {

    @Bean
    @ConditionalOnMissingBean(RetrievalConsistencyValidator.class)
    public RetrievalConsistencyValidator retrievalConsistencyValidator(
            ObjectProvider<ChunkIndexWriter> writers,
            ObjectProvider<EvidenceRetriever> retrievers) {
        return new RetrievalConsistencyValidator(writers, retrievers);
    }
}
