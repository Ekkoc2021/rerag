package com.rerag.service.ticket;

import com.rerag.common.ReragException;

/** Typed failure of a ticket import batch. */
public final class TicketImportException extends ReragException {

    public static final String ERROR_CODE_TICKET = "RERAG_TICKET_IMPORT_FAILED";
    public static final String ERROR_CODE_SOURCE = "RERAG_TICKET_SOURCE_INVALID";
    public static final String ERROR_CODE_SOURCE_UNAVAILABLE = "RERAG_TICKET_SOURCE_UNAVAILABLE";
    public static final String ERROR_CODE_MAPPING_FAILED = TicketMappingException.ERROR_CODE;

    public TicketImportException(String code, String message) {
        super(code, message);
    }

    public TicketImportException(String code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
