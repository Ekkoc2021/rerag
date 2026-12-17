package com.rerag.service.ticket;

import java.time.Instant;
import java.util.List;

/** Read port for a configured historical ticket source. */
public interface TicketSource {

    /**
     * Reads tickets. When {@code since} is non-null and the source maps an updated-at column, only
     * tickets updated strictly after {@code since} are returned; otherwise a full read is done.
     * The cursor is passed as a bound parameter, never interpolated into SQL.
     */
    List<RawTicket> fetchTickets(Instant since);

    /** Full snapshot read used by the import service so absent tickets can be withdrawn. */
    default List<RawTicket> fetchAll() {
        return fetchTickets(null);
    }
}
