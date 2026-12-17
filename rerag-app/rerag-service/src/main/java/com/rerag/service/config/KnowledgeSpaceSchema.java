package com.rerag.service.config;

import com.rerag.service.retrieval.Dimensions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Declared dimension schema for one knowledge space. Lists are validated and stored in declared
 * order as immutable lists. Conflict detection compares the full dimensions map (no configurable
 * conflict key in this phase).
 */
public record KnowledgeSpaceSchema(List<String> dimensions, List<String> requiredDimensions) {

    public static final KnowledgeSpaceSchema LEGACY = new KnowledgeSpaceSchema(
            List.of(Dimensions.PRODUCT, Dimensions.REGION, Dimensions.CHANNEL),
            List.of(Dimensions.PRODUCT, Dimensions.REGION, Dimensions.CHANNEL));

    public KnowledgeSpaceSchema {
        dimensions = normalize(dimensions, "dimensions", true);
        requiredDimensions = normalize(requiredDimensions, "requiredDimensions", false);
        if (!dimensions.containsAll(requiredDimensions)) {
            throw new IllegalArgumentException(
                    "requiredDimensions must be a subset of dimensions");
        }
    }

    public Set<String> dimensionSet() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(dimensions));
    }

    public boolean declaresAll(Map<String, String> map) {
        return unknownDimensions(map).isEmpty();
    }

    public boolean satisfiesRequired(Map<String, String> map) {
        return missingRequired(map).isEmpty();
    }

    /** Sorted dimension keys present in the map but not declared by this schema. */
    public List<String> unknownDimensions(Map<String, String> map) {
        Objects.requireNonNull(map, "dimensions");
        Set<String> declared = new TreeSet<>(dimensions);
        Set<String> unknown = new TreeSet<>();
        for (String key : map.keySet()) {
            if (!declared.contains(key)) {
                unknown.add(key);
            }
        }
        return List.copyOf(unknown);
    }

    /** Sorted required dimension keys missing from the map. */
    public List<String> missingRequired(Map<String, String> map) {
        Objects.requireNonNull(map, "dimensions");
        List<String> missing = new ArrayList<>();
        for (String key : requiredDimensions) {
            if (!map.containsKey(key)) {
                missing.add(key);
            }
        }
        return List.copyOf(missing);
    }

    private static List<String> normalize(List<String> values, String name, boolean nonEmpty) {
        if (values == null) {
            if (nonEmpty) {
                throw new IllegalArgumentException(name + " must not be empty");
            }
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null) {
                throw new IllegalArgumentException(name + " must not contain null");
            }
            String trimmed = value.strip();
            Dimensions.requireValidKey(trimmed);
            if (!unique.add(trimmed)) {
                throw new IllegalArgumentException(name + " contains duplicate: " + trimmed);
            }
            normalized.add(trimmed);
        }
        if (nonEmpty && normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        return List.copyOf(normalized);
    }
}
