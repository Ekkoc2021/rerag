package com.rerag.service.ticket;

import java.util.Optional;

/** Extracts reusable troubleshooting QA experience from one (already redacted) ticket. */
public interface QaExtractor {

    /**
     * Returns the extracted QA or empty when the ticket is explicitly skipped as non-reusable
     * chatter. Contract-breaking model output raises a typed contract exception; invocation-level
     * failures raise a model invocation exception.
     */
    Optional<ExtractedQa> extract(RawTicket ticket);
}
