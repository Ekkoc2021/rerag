package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Minimal error envelope. The trace id is present only when the caller supplied one. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(String code, String message, String traceId) {
}
