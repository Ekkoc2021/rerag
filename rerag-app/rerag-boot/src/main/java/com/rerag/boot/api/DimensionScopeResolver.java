package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchema;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.Dimensions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Conversion layer between wire input and the generic dimension map used by retrieval. It
 * normalizes the raw {@code dimensions} map through {@link Dimensions} and validates the result
 * against the relevant knowledge-space schema. Configured spaces accept only their declared
 * dimensions and enforce required dimensions; unconfigured spaces are open and accept any valid
 * dimension keys including an empty map. All failures are user-facing 400 errors.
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
     * effective spaces whose schema accepted the query dimensions and satisfied their required
     * dimensions. Open spaces always accept any valid dimensions, including none.
     */
    public ResolvedScope resolveScope(Map<String, String> rawDimensions,
                                      Set<String> grantedSpaces) {
        Objects.requireNonNull(grantedSpaces, "grantedSpaces");
        if (grantedSpaces.isEmpty()) {
            throw new InvalidRequestFieldException("grantedSpaces", "must not be empty");
        }
        Map<String, String> dimensions = normalize(rawDimensions);
        Set<String> unknown = registry.unknownDimensions(grantedSpaces, dimensions);
        if (!unknown.isEmpty()) {
            throw new InvalidRequestFieldException("dimensions",
                    "unknown dimension(s): " + String.join(", ", unknown));
        }
        Set<String> effective = registry.effectiveSpaces(grantedSpaces, dimensions);
        if (effective.isEmpty()) {
            throw missingRequiredFailure(grantedSpaces, dimensions);
        }
        Set<String> allowed = registry.allowedDimensions(effective, dimensions);
        return new ResolvedScope(dimensions, effective, allowed);
    }

    /** Resolves document metadata dimensions against the target knowledge space's schema. */
    public Map<String, String> resolveForUpload(String knowledgeSpace,
                                                Map<String, String> rawDimensions) {
        if (knowledgeSpace == null || knowledgeSpace.isBlank()) {
            throw new InvalidRequestFieldException("knowledgeBaseId", "must not be blank");
        }
        KnowledgeSpaceSchema schema = registry.schemaFor(knowledgeSpace.trim());
        Map<String, String> dimensions = normalize(rawDimensions);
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

    private static Map<String, String> normalize(Map<String, String> rawDimensions) {
        if (rawDimensions == null) {
            return Dimensions.of(Map.of());
        }
        try {
            return Dimensions.of(rawDimensions);
        } catch (IllegalArgumentException failure) {
            throw new InvalidRequestFieldException("dimensions", failure.getMessage());
        }
    }

    private InvalidRequestFieldException missingRequiredFailure(Set<String> grantedSpaces,
                                                                Map<String, String> dimensions) {
        List<String> missing = List.of();
        for (String space : grantedSpaces) {
            KnowledgeSpaceSchema schema = registry.schemaFor(space);
            if (!schema.open() && schema.declaresAll(dimensions)) {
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
        return new InvalidRequestFieldException(dimension,
                "is required by the knowledge space schema");
    }
}
