package com.rerag.common;

/** An application exception with a machine-readable error code. */
public class ReragException extends RuntimeException {
    private final String code;

    public ReragException(String code, String message) {
        super(message);
        this.code = code;
    }

    public ReragException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
