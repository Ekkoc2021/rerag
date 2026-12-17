package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchema;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.Dimensions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Business conversion layer between wire input and the generic dimension map used by retrieval.
 * It merges the optional legacy productCode/region/channel fields with the generic {@code
 * dimensions} map (rejecting disagreement), normalizes through {@link Dimensions}, and validates
 * the result against the relevant knowledge-space schema. All failures are user-facing 400 errors.
 */
public final class DimensionScopeResolver {

    private final KnowledgeSpaceSchemaRegistry registry;

    public DimensionScopeResolver(KnowledgeSpaceSchemaRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Resolved query dimensions plus the effective spaces that will actually be searched. */
    public record ResolvedScope(Map<String, String> dimensions, Set<String> effectiveSpaces,
                                Set<String> allowedDimensions) {
    }

    /**
     * Resolves a query scope against the granted knowledge spaces and narrows retrieval to the
     * effective spaces whose schema declared all query dimensions and satisfied their required
     * dimensions.
     */
    public ResolvedScope resolveScope(String productCode, String region, String channel,
                                      Map<String, String> rawDimensions,
                                      Set<String> grantedSpaces) {
        Objects.requireNonNull(grantedSpaces, "grantedSpaces");
        if (grantedSpaces.isEmpty()) {
            throw new InvalidRequestFieldException("grantedSpaces", "must not be empty");
        }
        Map<String, String> dimensions = merge(productCode, region, channel, rawDimensions);
        Set<String> unknown = registry.unknownDimensions(grantedSpaces, dimensions);
        if (!unknown.isEmpty()) {
            throw new InvalidRequestFieldException("dimensions",
                    "unknown dimension(s): " + String.join(", ", unknown));
        }
        Set<String> effective = registry.effectiveSpaces(grantedSpaces, dimensions);
        if (effective.isEmpty()) {
            throw missingRequiredFailure(grantedSpaces, dimensions);
        }
        Set<String> allowed = registry.allowedDimensions(effective);
        return new ResolvedScope(dimensions, effective, allowed);
    }

    /** Resolves document metadata dimensions against the target knowledge space's schema. */
    public Map<String, String> resolveForUpload(String knowledgeSpace, String productCode,
                                                String region, String channel,
                                                Map<String, String> rawDimensions) {
        if (knowledgeSpace == null || knowledgeSpace.isBlank()) {
            throw new InvalidRequestFieldException("knowledgeBaseId", "must not be blank");
        }
        KnowledgeSpaceSchema schema = registry.schemaFor(knowledgeSpace.trim());
        Map<String, String> dimensions = merge(productCode, region, channel, rawDimensions);
        List<String> unknown = schema.unknownDimensions(dimensions);
        if (!unknown.isEmpty()) {
            throw new InvalidRequestFieldException("dimensions",
                    "unknown dimension(s): " + String.join(", ", unknown));
        }
        List<String> missing = schema.missingRequired(dimensions);
        if (!missing.isEmpty()) {
            throw missingFailure(missing.get(0));
        }
        return dimensions;
    }

    private Map<String, String> merge(String productCode, String region, String channel,
                                      Map<String, String> rawDimensions) {
        Map<String, String> merged = new LinkedHashMap<>();
        if (rawDimensions != null) {
            try {
                merged.putAll(Dimensions.of(rawDimensions));
            } catch (IllegalArgumentException failure) {
                throw new InvalidRequestFieldException("dimensions", failure.getMessage());
            }
        }
        putLegacy(merged, Dimensions.PRODUCT, "productCode", productCode);
        putLegacy(merged, Dimensions.REGION, "region", region);
        putLegacy(merged, Dimensions.CHANNEL, "channel", channel);
        try {
            return Dimensions.of(merged);
        } catch (IllegalArgumentException failure) {
            throw new InvalidRequestFieldException("dimensions", failure.getMessage());
        }
    }

    private static void putLegacy(Map<String, String> merged, String key, String field,
                                  String value) {
        if (value == null) {
            return;
        }
        if (value.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException(field, "must not contain NUL");
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            throw new InvalidRequestFieldException(field, "must not be blank");
        }
        String existing = merged.get(key);
        if (existing != null && !existing.equals(trimmed)) {
            throw new InvalidRequestFieldException(field,
                    "conflicts with dimensions." + key);
        }
        merged.put(key, trimmed);
    }

    private InvalidRequestFieldException missingRequiredFailure(Set<String> grantedSpaces,
                                                                Map<String, String> dimensions) {
        List<String> missing = List.of();
        for (String space : grantedSpaces) {
            KnowledgeSpaceSchema schema = registry.schemaFor(space);
            if (schema.declaresAll(dimensions)) {
                List<String> candidate = schema.missingRequired(dimensions);
                if (missing.isEmpty() || candidate.size() < missing.size()) {
                    missing = candidate;
                }
            }
        }
        if (!missing.isEmpty()) {
            return missingFailure(missing.get(0));
        }
        return new InvalidRequestFieldException("dimensions",
                "do not satisfy any granted knowledge space schema");
    }

    private static InvalidRequestFieldException missingFailure(String dimension) {
        String field = Dimensions.legacyFieldName(dimension);
        return new InvalidRequestFieldException(field,
                "is required by the knowledge space schema");
    }
}
