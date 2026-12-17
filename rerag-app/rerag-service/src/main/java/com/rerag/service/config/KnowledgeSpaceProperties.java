package com.rerag.service.config;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Per-knowledge-space dimension schema configuration under {@code rerag.knowledge-spaces}.
 * A configured space declares which dimension names may appear on its documents and queries and
 * which of them are required. Unconfigured spaces fall back to the built-in legacy schema
 * {@code product/region/channel}. Conflict detection currently compares the full dimensions map
 * for equality; a configurable conflict key is a follow-up policy item.
 */
@ConfigurationProperties(prefix = "rerag.knowledge-spaces")
public record KnowledgeSpaceProperties(Map<String, SpaceDefinition> spaces) {

    public KnowledgeSpaceProperties {
        spaces = spaces == null ? Map.of() : Map.copyOf(spaces);
    }

    public record SpaceDefinition(List<String> dimensions, List<String> requiredDimensions) {
    }
}
