package com.rerag.service.reasoning;

import com.rerag.common.ReragException;

/**
 * The model answered, but the answer violates the adapter contract: malformed JSON, missing or
 * invalid fields, unknown verdicts, unknown citations, duplicate ids or an empty plan. The
 * orchestration layer may degrade this failure because the model call itself did succeed.
 */
public final class LlmResponseException extends ReragException {

    public static final String ERROR_CODE = "RERAG_LLM_RESPONSE_INVALID";

    public LlmResponseException(String message) {
        super(ERROR_CODE, message);
    }

    public LlmResponseException(String message, Throwable cause) {
        super(ERROR_CODE, message, cause);
    }
}
