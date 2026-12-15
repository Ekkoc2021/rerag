package com.rerag.service.reasoning;

import com.rerag.common.ReragException;

/**
 * The model call itself failed: gateway unavailable, timeout, transport error or another
 * invocation-level failure. The orchestration layer must let this propagate instead of treating it
 * as a malformed answer and degrading.
 */
public final class ModelInvocationException extends ReragException {

    public static final String ERROR_CODE = "RERAG_MODEL_INVOCATION_FAILED";

    public ModelInvocationException(String message, Throwable cause) {
        super(ERROR_CODE, message, cause);
    }
}
