package com.rerag.service.reasoning;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * Server-resolved request scope. Grants are supplied by the caller's authorization context, never
 * parsed from the question text, so a question cannot widen what evidence is visible.
 */
public record RequestScope(String productCode, String region, String channel, Instant asOf,
                           Set<String> grantedSpaces) {

    public RequestScope {
        if (productCode != null && productCode.isBlank()) {
            throw new IllegalArgumentException("productCode must not be blank when present");
        }
        requireText(region, "region");
        requireText(channel, "channel");
        Objects.requireNonNull(asOf, "asOf");
        grantedSpaces = Set.copyOf(Objects.requireNonNull(grantedSpaces, "grantedSpaces"));
        grantedSpaces.forEach(space -> requireText(space, "granted space"));
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
