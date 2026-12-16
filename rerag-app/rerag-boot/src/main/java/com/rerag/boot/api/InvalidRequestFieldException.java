package com.rerag.boot.api;

import com.rerag.common.ReragException;

/** A syntactically valid request carried a field value that cannot be parsed. */
public final class InvalidRequestFieldException extends ReragException {

    private final String field;

    public InvalidRequestFieldException(String field, String message) {
        super(ApiErrorCodes.REQUEST_INVALID, field + ": " + message);
        this.field = field;
    }

    public String getField() {
        return field;
    }
}
