package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;

/** Optional request body for creating a conversation. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConversationCreateRequest(
        @Size(max = 200, message = "must be at most 200 characters") String title) {
}
