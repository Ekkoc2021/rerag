package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Public request body for {@code POST /api/v1/answers}. Grants are deliberately absent: they come
 * only from the server-resolved identity, so unknown body properties are ignored rather than
 * merged into the authorization scope. Generic {@code dimensions} are validated against the
 * granted knowledge-space schemas by the mapper; the model never sees or invents them.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AnswerRequest(
        @Size(max = 2000, message = "must be at most 2000 characters")
        String question,
        Map<String, String> dimensions,
        String asOf) {
}
