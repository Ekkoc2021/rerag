package com.rerag.boot.governance;

/** Invoked inside the transaction which moves the publication pointer. */
public interface PublicationGuard {
    void requireEligible(String agentRef);
}
