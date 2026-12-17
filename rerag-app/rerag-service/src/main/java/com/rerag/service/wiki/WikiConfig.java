package com.rerag.service.wiki;

import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Optional auto-configuration for the Wiki connector. It activates only when
 * {@code rerag.wiki.base-url} is present, binds and validates {@link WikiProperties}, and creates
 * the default {@link HttpWikiSource} and {@link WikiSyncService} unless the application provides
 * its own beans.
 *
 * <p>The source and parser clients are lazy HTTP factories: constructing the beans performs no
 * network I/O, so in memory retrieval mode the context starts without contacting the Wiki,
 * parser or model endpoints. A sync requires the complete ingestion stack — a
 * {@link ParserClient}, an {@link IngestService} backed by it and a
 * {@link DocumentVersionStore}. No scheduler, cursor persistence or catalog integration is
 * registered here.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rerag.wiki", name = "base-url")
@EnableConfigurationProperties(WikiProperties.class)
public class WikiConfig {

    @Bean
    @ConditionalOnMissingBean
    public WikiSource wikiSource(WikiProperties properties) {
        return new HttpWikiSource(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public WikiSyncService wikiSyncService(WikiSource wikiSource, ParserClient parserClient,
                                           IngestService ingestService,
                                           DocumentVersionStore versionStore,
                                           WikiProperties properties) {
        // ParserClient is required so the connector only wires with a complete ingestion pipeline;
        // IngestService already owns and invokes it lazily when a page is synced.
        Objects.requireNonNull(parserClient, "parserClient");
        return new WikiSyncService(wikiSource, ingestService, versionStore, properties);
    }
}
