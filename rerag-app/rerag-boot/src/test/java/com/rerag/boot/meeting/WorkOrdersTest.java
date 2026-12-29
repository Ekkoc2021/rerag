package com.rerag.boot.meeting;

import com.rerag.boot.meeting.WorkOrders.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class WorkOrdersTest {
    @Test void requiresReviewEvenAfterRepair() {
        State state=WorkOrders.next(State.DRAFT,Action.CONFIRM,null);
        assertEquals(State.SUBMITTED,state);
        state=WorkOrders.next(state,Action.ACCEPT,null);
        assertEquals(State.ACCEPTED,state);
        state=WorkOrders.next(state,Action.RESOLVE,Fix.CABLE);
        assertEquals(State.RESOLVED,state);
        assertEquals(State.SUBMITTED, WorkOrders.next(state,Action.REOPEN,null));
        assertEquals(State.REVIEWED, WorkOrders.next(state,Action.REVIEW,null));
    }

    @Test void rejectsSkippedOrContradictorySteps() {
        assertThrows(ResponseStatusException.class,()->WorkOrders.next(State.DRAFT,Action.ACCEPT,null));
        assertThrows(ResponseStatusException.class,()->WorkOrders.next(State.ACCEPTED,Action.RESOLVE,null));
        assertThrows(ResponseStatusException.class,()->WorkOrders.next(State.DRAFT,Action.CONFIRM,Fix.CABLE));
        for (Action action : Action.values()) {
            assertThrows(ResponseStatusException.class,()->WorkOrders.next(State.REVIEWED,action,null));
        }
    }
}
