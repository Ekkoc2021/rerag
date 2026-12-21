package com.rerag.boot.api;

import com.rerag.common.ReragException;

/** A requestId was already completed in this conversation with a different request payload. */
public final class RequestIdConflictException extends ReragException {

    public RequestIdConflictException() {
        super(ApiErrorCodes.REQUEST_ID_CONFLICT,
                "requestId was already used with a different request payload");
    }
}
