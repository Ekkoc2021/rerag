package com.rerag.boot.api;

import com.rerag.common.ReragException;

/** The caller identity is missing or has no granted knowledge spaces. */
public final class UserNotAuthorizedException extends ReragException {

    public static final String ERROR_CODE = "RERAG_USER_NOT_AUTHORIZED";

    public UserNotAuthorizedException(String message) {
        super(ERROR_CODE, message);
    }
}
