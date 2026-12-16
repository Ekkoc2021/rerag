package com.rerag.boot.api;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Development-only resolver backed by a static configuration map. It is fail-closed: an unknown,
 * blank or unconfigured user has no grants, and a user configured without any usable space is
 * treated the same way.
 */
public final class InMemoryUserGrantResolver implements UserGrantResolver {

    private final Map<String, Set<String>> grantsByUser;

    public InMemoryUserGrantResolver(Map<String, Set<String>> grantsByUser) {
        Map<String, Set<String>> normalized = new LinkedHashMap<>();
        if (grantsByUser != null) {
            grantsByUser.forEach((userId, spaces) -> {
                if (userId == null || userId.isBlank() || spaces == null) {
                    return;
                }
                Set<String> nonBlankSpaces = new LinkedHashSet<>();
                for (String space : spaces) {
                    if (space != null && !space.isBlank()) {
                        nonBlankSpaces.add(space.trim());
                    }
                }
                if (!nonBlankSpaces.isEmpty()) {
                    normalized.put(userId.trim(), Set.copyOf(nonBlankSpaces));
                }
            });
        }
        this.grantsByUser = Map.copyOf(normalized);
    }

    @Override
    public Optional<Set<String>> resolve(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(grantsByUser.get(userId.trim()));
    }
}
