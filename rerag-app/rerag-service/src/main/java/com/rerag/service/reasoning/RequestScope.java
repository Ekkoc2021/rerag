package com.rerag.service.reasoning;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Server-resolved request scope. Grants are supplied by the caller's authorization context, never
 * parsed from the question text, so a question cannot widen what evidence is visible. The
 * {@code grantedSpaces} on the scope are the effective retrieval spaces chosen by the API
 * conversion layer (the subset of user grants whose schema accepted the query dimensions), and
 * {@code allowedDimensions} is the union of dimensions accepted by those effective schemas.
 */
public record RequestScope(Map<String, String> dimensions, Set<String> allowedDimensions,
                           Instant asOf, Set<String> grantedSpaces, Set<String> multiTopicVersions) {

    public RequestScope(Map<String, String> dimensions, Set<String> allowedDimensions,
                        Instant asOf, Set<String> grantedSpaces) {
        this(dimensions, allowedDimensions, asOf, grantedSpaces, Set.of());
    }

    public RequestScope {
        multiTopicVersions = Set.copyOf(multiTopicVersions);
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

    /** Convenience constructor where only the dimensions actually present are allowed. */
    public RequestScope(Map<String, String> dimensions, Instant asOf, Set<String> grantedSpaces) {
        this(dimensions, dimensions == null ? Set.of() : dimensions.keySet(), asOf, grantedSpaces);
    }

    /** Course-specific syntax is never enabled on a mixed or business request. */
    public boolean courseOnly() {
        return grantedSpaces.equals(Set.of("course"));
    }

    public boolean allowsDimension(String key) {
        return allowedDimensions.contains(key);
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
