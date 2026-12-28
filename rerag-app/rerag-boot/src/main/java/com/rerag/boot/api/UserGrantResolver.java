package com.rerag.boot.api;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the knowledge-space grants of the authenticated caller. This is the only source of
 * grants: the question text and the request body can never widen what evidence is visible.
 * Implementations must fail closed and return empty for an unknown or missing user.
 */
public interface UserGrantResolver {

    /** Returns the granted spaces for this server-resolved user, or empty when unauthorized. */
    Optional<Set<String>> resolve(String userId);

    /** Static grants never change during the lifetime of a development instance. */
    default boolean permitsHistory(String userId, Instant createdAt) {
        return true;
    }

    /** Dynamic policies may allow withdrawal from a strict subset of visible spaces. */
    default Set<String> withdrawalSpaces(String userId, String documentId) {
        return resolve(userId).orElse(Set.of());
    }
}
