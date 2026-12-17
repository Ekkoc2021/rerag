package com.rerag.service.reasoning;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Server-resolved request scope. Grants are supplied by the caller's authorization context, never
 * parsed from the question text, so a question cannot widen what evidence is visible. The
 * {@code grantedSpaces} on the scope are the effective retrieval spaces chosen by the API
 * conversion layer (the subset of user grants whose schema accepted the query dimensions), and
 * {@code allowedDimensions} is the union of dimensions declared by those effective schemas; the
 * planner/retriever use it to decide whether a legacy model-proposed product code may be added.
 */
public record RequestScope(Map<String, String> dimensions, Set<String> allowedDimensions,
                           Instant asOf, Set<String> grantedSpaces) {

    public RequestScope {
        dimensions = Dimensions.of(dimensions);
        Objects.requireNonNull(allowedDimensions, "allowedDimensions");
        TreeSet<String> normalizedAllowed = new TreeSet<>();
        for (String key : allowedDimensions) {
            Dimensions.requireValidKey(key);
            normalizedAllowed.add(key);
        }
        allowedDimensions = Collections.unmodifiableSet(normalizedAllowed);
        Objects.requireNonNull(asOf, "asOf");
        grantedSpaces = Set.copyOf(Objects.requireNonNull(grantedSpaces, "grantedSpaces"));
        grantedSpaces.forEach(space -> requireText(space, "granted space"));
    }

    /**
     * Convenience constructor for direct generic scopes: only the dimensions actually present are
     * considered allowed (no implicit product fallback).
     */
    public RequestScope(Map<String, String> dimensions, Instant asOf, Set<String> grantedSpaces) {
        this(dimensions, dimensions == null ? Set.of() : dimensions.keySet(), asOf, grantedSpaces);
    }

    /** Backward-compatible constructor mapping legacy fields to dimension keys. */
    public RequestScope(String productCode, String region, String channel, Instant asOf,
                        Set<String> grantedSpaces) {
        this(legacyDimensions(productCode, region, channel),
                Set.of(Dimensions.PRODUCT, Dimensions.REGION, Dimensions.CHANNEL),
                asOf, grantedSpaces);
    }

    public boolean allowsDimension(String key) {
        return allowedDimensions.contains(key);
    }

    private static Map<String, String> legacyDimensions(String productCode, String region,
                                                        String channel) {
        if (productCode != null && productCode.isBlank()) {
            throw new IllegalArgumentException("productCode must not be blank when present");
        }
        requireText(region, "region");
        requireText(channel, "channel");
        Map<String, String> dims = new LinkedHashMap<>();
        if (productCode != null) {
            dims.put(Dimensions.PRODUCT, productCode);
        }
        dims.put(Dimensions.REGION, region);
        dims.put(Dimensions.CHANNEL, channel);
        return dims;
    }

    public String productCode() {
        return dimensions.get(Dimensions.PRODUCT);
    }

    public String region() {
        return dimensions.get(Dimensions.REGION);
    }

    public String channel() {
        return dimensions.get(Dimensions.CHANNEL);
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
