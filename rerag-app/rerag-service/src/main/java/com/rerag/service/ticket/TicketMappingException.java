package com.rerag.service.ticket;

/** A ticket query row or configuration could not be mapped into a valid ticket or chunk. */
public final class TicketMappingException extends IllegalArgumentException {

    public static final String ERROR_CODE = "RERAG_TICKET_MAPPING_FAILED";

    public TicketMappingException(String message) {
        super(message);
    }

    public TicketMappingException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Stable error code for mapping and validation failures. */
    public String getCode() {
        return ERROR_CODE;
    }
}
