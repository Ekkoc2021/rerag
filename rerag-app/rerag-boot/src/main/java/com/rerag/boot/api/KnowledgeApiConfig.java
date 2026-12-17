package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.IngestService;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the document API. Ingest and catalog are looked up optionally so an application that
 * provides a custom retrieval stack without the memory ingestion stack still starts; the service
 * then fails closed with 503 on the document endpoints.
 */
@Configuration(proxyBeanMethods = false)
public class KnowledgeApiConfig {

    @Bean
    @ConditionalOnMissingBean
    public DocumentRequestMapper documentRequestMapper(
            ObjectProvider<KnowledgeSpaceSchemaRegistry> schemaRegistry) {
        return new DocumentRequestMapper(schemaRegistry.getIfAvailable(
                KnowledgeSpaceSchemaRegistry::legacyDefault));
    }

    @Bean
    @ConditionalOnMissingBean
    public DocumentResponseMapper documentResponseMapper() {
        return new DocumentResponseMapper();
    }

    @Bean
    @ConditionalOnMissingBean
    public DocumentCatalogService documentCatalogService(
            ObjectProvider<IngestService> ingestServices,
            ObjectProvider<DocumentCatalog> catalogs,
            UserGrantResolver userGrantResolver,
            DocumentRequestMapper requestMapper,
            DocumentResponseMapper responseMapper,
            Clock clock) {
        return new DocumentCatalogService(ingestServices.getIfAvailable(),
                catalogs.getIfAvailable(), userGrantResolver, requestMapper, responseMapper, clock);
    }
}
