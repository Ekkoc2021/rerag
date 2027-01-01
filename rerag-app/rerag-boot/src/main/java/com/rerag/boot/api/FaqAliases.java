package com.rerag.boot.api;

import com.rerag.service.cache.CacheKey;
import java.util.*;

/** Reviewed public FAQ equivalences. Similarity alone never grants access to a cached answer. */
final class FaqAliases {
    private final Map<String,String> canonical = new HashMap<>();

    FaqAliases(String rules) {
        if (rules.isBlank()) return;
        for (String line : rules.split(";")) {
            String[] entries = line.split("\\|",-1);
            if (entries.length < 2) throw new IllegalArgumentException("Missing FAQ variant");
            String identity = CacheKey.normalizeQuestion(entries[0]);
            for (String spelling : entries) {
                String normalized = CacheKey.normalizeQuestion(spelling);
                if (normalized.isEmpty() || normalized.length()>128 || normalized.matches(".*[0-9].*")
                        || canonical.putIfAbsent(normalized,identity) != null)
                    throw new IllegalArgumentException("Unsafe or ambiguous FAQ rule");
            }
        }
    }

    String identity(CacheKey key) {
        if (key.conversationId() != null || !key.dimensions().isEmpty()
                || !key.grantedSpaces().equals(List.of("course"))) return key.question();
        return canonical.getOrDefault(key.question(),key.question());
    }
}
