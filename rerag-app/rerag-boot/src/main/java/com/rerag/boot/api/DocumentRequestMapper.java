package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Validates the wire upload body and combines it with the knowledge space taken from the path. The
 * path is authoritative: an optional body {@code knowledgeSpace} is only checked for equality, so a
 * caller cannot move a document into another space. Dimensions are merged from the generic map and
 * legacy fields and validated against the target space's schema. Extension and size limits stay in
 * {@link com.rerag.service.ingest.IngestService} so ingestion policy has one owner.
 */
public final class DocumentRequestMapper {

    private final DimensionScopeResolver scopeResolver;

    public DocumentRequestMapper() {
        this(KnowledgeSpaceSchemaRegistry.legacyDefault());
    }

    public DocumentRequestMapper(KnowledgeSpaceSchemaRegistry registry) {
        this.scopeResolver = new DimensionScopeResolver(registry);
    }

    public DocumentMetadata toMetadata(String knowledgeBaseId, DocumentUploadRequest request) {
        Objects.requireNonNull(request, "request");
        String knowledgeSpace = requireText(knowledgeBaseId, "knowledgeBaseId");
        requireMatchingSpace(knowledgeSpace, request.knowledgeSpace());
        Long version = request.version();
        if (version == null || version <= 0) {
            throw new InvalidRequestFieldException("version", "must be positive");
        }
        Instant validFrom = parseInstant(request.validFrom(), "validFrom");
        Instant validUntil = parseInstant(request.validUntil(), "validUntil");
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new InvalidRequestFieldException("validUntil", "must be after validFrom");
        }
        Map<String, String> dimensions = scopeResolver.resolveForUpload(knowledgeSpace,
                request.productCode(), request.region(), request.channel(),
                request.dimensions());
        return new DocumentMetadata(
                requireText(request.documentId(), "documentId"),
                version,
                knowledgeSpace,
                trustLevel(request.trustLevel()),
                dimensions,
                validFrom,
                validUntil);
    }

    private static void requireMatchingSpace(String knowledgeSpace, String bodySpace) {
        if (bodySpace != null && !bodySpace.isBlank()
                && !knowledgeSpace.equals(bodySpace.trim())) {
            throw new InvalidRequestFieldException("knowledgeSpace",
                    "must match the knowledge base in the path");
        }
    }

    private static TrustLevel trustLevel(String value) {
        if (value == null || value.isBlank()) {
            return TrustLevel.OFFICIAL;
        }
        try {
            return TrustLevel.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new InvalidRequestFieldException("trustLevel",
                    "must be OFFICIAL or EXPERIENCE");
        }
    }

    private static Instant parseInstant(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.trim()).toInstant();
        } catch (DateTimeParseException failure) {
            throw new InvalidRequestFieldException(field,
                    "must be an ISO-8601 date-time with an offset");
        }
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidRequestFieldException(field, "must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException(field, "must not contain NUL");
        }
        return value.trim();
    }
}
