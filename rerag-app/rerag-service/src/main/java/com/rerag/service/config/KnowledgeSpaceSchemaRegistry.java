package com.rerag.service.config;

import com.rerag.service.retrieval.Dimensions;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Resolves the dimension schema for a knowledge space. Configured spaces use their declared schema
 * (declared dimensions plus required dimensions); every other space uses
 * {@link KnowledgeSpaceSchema#OPEN}, which accepts any valid dimension keys including none.
 */
public final class KnowledgeSpaceSchemaRegistry {

    public static final Pattern SPACE_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final Map<String, KnowledgeSpaceSchema> schemas;

    public KnowledgeSpaceSchemaRegistry(Map<String, KnowledgeSpaceSchema> schemas) {
        Objects.requireNonNull(schemas, "schemas");
        Map<String, KnowledgeSpaceSchema> copy = new LinkedHashMap<>();
        for (Map.Entry<String, KnowledgeSpaceSchema> entry : schemas.entrySet()) {
            String space = entry.getKey();
            if (space == null || space.isBlank() || !SPACE_NAME.matcher(space).matches()) {
                throw new IllegalArgumentException("invalid knowledge space name: " + space);
            }
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("schema must not be null for space " + space);
            }
            copy.put(space, entry.getValue());
        }
        this.schemas = Collections.unmodifiableMap(copy);
    }

    /** Registry without configured schemas: every space is open/permissive. */
    public static KnowledgeSpaceSchemaRegistry openDefault() {
        return new KnowledgeSpaceSchemaRegistry(Map.of());
    }

    public static KnowledgeSpaceSchemaRegistry fromProperties(KnowledgeSpaceProperties properties) {
        Objects.requireNonNull(properties, "properties");
        Map<String, KnowledgeSpaceSchema> schemas = new LinkedHashMap<>();
        for (Map.Entry<String, KnowledgeSpaceProperties.SpaceDefinition> entry
                : properties.spaces().entrySet()) {
            String space = entry.getKey();
            KnowledgeSpaceProperties.SpaceDefinition definition = entry.getValue();
            if (definition == null) {
                throw new IllegalArgumentException(
                        "knowledge space schema must not be null: " + space);
            }
            schemas.put(space, new KnowledgeSpaceSchema(definition.dimensions(),
                    definition.requiredDimensions()));
        }
        return new KnowledgeSpaceSchemaRegistry(schemas);
    }

    /** Returns the configured schema or the open default for unconfigured spaces. */
    public KnowledgeSpaceSchema schemaFor(String space) {
        if (space == null || space.isBlank()) {
            throw new IllegalArgumentException("knowledgeSpace must not be blank");
        }
        KnowledgeSpaceSchema configured = schemas.get(space);
        return configured == null ? KnowledgeSpaceSchema.OPEN : configured;
    }

    public boolean isConfigured(String space) {
        return schemas.containsKey(space);
    }

    /** Union of every dimension declared by at least one granted space schema. */
    public Set<String> declaredDimensions(Iterable<String> spaces) {
        Set<String> declared = new TreeSet<>();
        for (String space : spaces) {
            declared.addAll(schemaFor(space).dimensions());
        }
        return Collections.unmodifiableSet(declared);
    }

    /**
     * Sorted keys in the map not accepted by any granted space. If any granted space is open, every
     * valid dimension key is accepted.
     */
    public Set<String> unknownDimensions(Iterable<String> spaces, Map<String, String> dimensions) {
        Objects.requireNonNull(dimensions, "dimensions");
        for (String key : dimensions.keySet()) {
            Dimensions.requireValidKey(key);
        }
        boolean hasOpenSpace = false;
        for (String space : spaces) {
            if (schemaFor(space).open()) {
                hasOpenSpace = true;
                break;
            }
        }
        if (hasOpenSpace) {
            return Collections.unmodifiableSet(new TreeSet<>());
        }
        Set<String> declared = declaredDimensions(spaces);
        Set<String> unknown = new TreeSet<>();
        for (String key : dimensions.keySet()) {
            if (!declared.contains(key)) {
                unknown.add(key);
            }
        }
        return Collections.unmodifiableSet(unknown);
    }

    /**
     * Returns the granted spaces whose schema accepts the query: open spaces always match, while a
     * configured space matches only when it declares every query dimension and all its required
     * dimensions are present. Retrieval must use only these effective spaces so one grant can
     * never widen another schema's query.
     */
    public Set<String> effectiveSpaces(Iterable<String> spaces, Map<String, String> dimensions) {
        Objects.requireNonNull(dimensions, "dimensions");
        Set<String> effective = new TreeSet<>();
        for (String space : spaces) {
            KnowledgeSpaceSchema schema = schemaFor(space);
            if (schema.declaresAll(dimensions) && schema.satisfiesRequired(dimensions)) {
                effective.add(space);
            }
        }
        return Collections.unmodifiableSet(effective);
    }

    /** Union of every dimension declared by at least one granted space schema. */
    public Set<String> allowedDimensions(Iterable<String> spaces) {
        return declaredDimensions(spaces);
    }

    /**
     * Allowed dimension keys for effective spaces, including the query's own keys for open spaces
     * because an open schema accepts arbitrary dimensions.
     */
    public Set<String> allowedDimensions(Iterable<String> spaces, Map<String, String> dimensions) {
        Objects.requireNonNull(dimensions, "dimensions");
        Set<String> allowed = new TreeSet<>();
        for (String space : spaces) {
            KnowledgeSpaceSchema schema = schemaFor(space);
            if (schema.open()) {
                allowed.addAll(dimensions.keySet());
            } else {
                allowed.addAll(schema.dimensions());
            }
        }
        return Collections.unmodifiableSet(allowed);
    }
}
