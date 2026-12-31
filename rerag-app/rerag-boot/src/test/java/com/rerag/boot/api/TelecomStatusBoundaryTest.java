package com.rerag.boot.api;

import com.rerag.boot.telecom.TicketTool;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelecomStatusBoundaryTest {
    @Test void missingDispatcherNeverMakesStatusAnOrdinaryQuestion() {
        var pipeline = mock(ManagedPipeline.class, CALLS_REAL_METHODS);
        String question = "工单 f101 和 N211 的进度";
        assertTrue(pipeline.liveBusiness(question));
        assertFalse(pipeline.liveBusiness("工单归档材料有哪些"));
        assertEquals("工单 （编号已省略） 和 （编号已省略） 的进度",TicketTool.withoutReference(question));
        var request = new ReasoningRequest(question, mock(RequestScope.class));
        // No binding, client, or judge should be needed for the denial.
        assertThrows(IllegalArgumentException.class, () -> pipeline.evaluate(request,null,null));
    }
}
