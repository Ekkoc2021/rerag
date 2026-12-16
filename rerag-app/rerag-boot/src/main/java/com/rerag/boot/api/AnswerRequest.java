package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Public request body for {@code POST /api/v1/answers}. Grants are deliberately absent: they come
 * only from the server-resolved identity, so unknown body properties are ignored rather than
 * merged into the authorization scope. Scope identifiers are restricted to a short, safe alphabet
 * before they reach retrieval or a prompt.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AnswerRequest(
        @NotBlank(message = "must not be blank")
        @Size(max = 2000, message = "must be at most 2000 characters")
        String question,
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
        String asOf) {
}
