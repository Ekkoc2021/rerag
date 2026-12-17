package com.rerag.service.sync;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds business-table sources from {@code rerag.business-db.sources[...]}. Sources are validated
 * while binding so a missing mapping, malformed template, unsafe SQL, duplicate source id or
 * duplicate documentId across different sources fails startup.
 */
@ConfigurationProperties(prefix = "rerag.business-db")
public record BusinessDbProperties(List<BusinessDbSourceConfig> sources) {

    public BusinessDbProperties {
        if (sources == null) {
            sources = List.of();
        }
        Set<String> ids = new HashSet<>();
        Set<String> documentIds = new HashSet<>();
        for (BusinessDbSourceConfig source : sources) {
            if (source == null) {
                throw new IllegalArgumentException("sources must not contain null");
            }
            if (!ids.add(source.id())) {
                throw new IllegalArgumentException(
                        "Duplicate business DB source id: " + source.id());
            }
            if (!documentIds.add(source.documentId())) {
                throw new IllegalArgumentException(
                        "Duplicate business DB documentId: " + source.documentId());
            }
        }
        sources = List.copyOf(sources);
    }

    public Optional<BusinessDbSourceConfig> source(String sourceId) {
        return sources.stream().filter(source -> source.id().equals(sourceId)).findFirst();
    }
}
