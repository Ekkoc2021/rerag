package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Public request body for {@code POST /api/v1/answers}. Grants are deliberately absent: they come
 * only from the server-resolved identity, so unknown body properties are ignored rather than
 * merged into the authorization scope. Scope identifiers are restricted to a short, safe alphabet
 * before they reach retrieval or a prompt. Generic {@code dimensions} are validated against the
 * granted knowledge-space schemas; legacy productCode/region/channel remain optional shorthand.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AnswerRequest(
        // Blank/missing questions are validated alongside the schema-dependent dimensions in
        // AnswerRequestMapper so a legacy request missing required dimensions reports both fields.
        @Size(max = 2000, message = "must be at most 2000 characters")
        String question,
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String productCode,
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String region,
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String channel,
        String asOf,
        Map<String, String> dimensions) {

    /** Backward-compatible constructor for callers that only send legacy scope fields. */
    public AnswerRequest(String question, String productCode, String region, String channel,
                         String asOf) {
        this(question, productCode, region, channel, asOf, null);
    }
}
