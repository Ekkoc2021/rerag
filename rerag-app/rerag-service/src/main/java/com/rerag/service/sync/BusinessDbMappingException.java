package com.rerag.service.sync;

/** A row or template could not be mapped into a valid evidence chunk. */
public final class BusinessDbMappingException extends IllegalArgumentException {

    public BusinessDbMappingException(String message) {
        super(message);
    }

    public BusinessDbMappingException(String message, Throwable cause) {
        super(message, cause);
    }
}
