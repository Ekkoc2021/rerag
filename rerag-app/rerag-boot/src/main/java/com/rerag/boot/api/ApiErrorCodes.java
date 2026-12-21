package com.rerag.boot.api;

/** Stable machine-readable codes for the answer API error envelope. */
public final class ApiErrorCodes {

    public static final String REQUEST_INVALID = "RERAG_REQUEST_INVALID";
    public static final String INTERNAL_ERROR = "RERAG_INTERNAL_ERROR";
    public static final String CONVERSATION_NOT_FOUND = "RERAG_CONVERSATION_NOT_FOUND";
    public static final String CONVERSATION_CONFLICT = "RERAG_CONVERSATION_CONFLICT";
    public static final String REQUEST_ID_CONFLICT = "RERAG_REQUEST_ID_CONFLICT";

    private ApiErrorCodes() {
    }
}
