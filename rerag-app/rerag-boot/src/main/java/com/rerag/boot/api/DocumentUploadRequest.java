package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Public body for {@code POST /api/v1/knowledge-bases/{knowledgeBaseId}/documents}. The knowledge
 * space is taken from the path; an optional {@code knowledgeSpace} is accepted only to detect a
 * mismatch and can never widen the authorization scope. Content limits and the supported extension
 * list are enforced by {@code IngestService}, which owns ingestion policy.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DocumentUploadRequest(
        @NotBlank(message = "must not be blank")
        @Size(max = 128, message = "must be at most 128 characters")
        @Pattern(regexp = "[A-Za-z0-9_.-]+",
                message = "must contain only letters, digits, underscore, hyphen or dot")
        String documentId,
        @NotBlank(message = "must not be blank")
        @Size(max = 255, message = "must be at most 255 characters")
        String filename,
        @NotBlank(message = "must not be blank")
        String content,
        @NotNull(message = "must be provided")
        @Positive(message = "must be positive")
        Long version,
        @NotBlank(message = "must not be blank")
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String productCode,
        @NotBlank(message = "must not be blank")
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String region,
        @NotBlank(message = "must not be blank")
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String channel,
        String validFrom,
        String validUntil,
        String trustLevel,
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String knowledgeSpace) {
}
