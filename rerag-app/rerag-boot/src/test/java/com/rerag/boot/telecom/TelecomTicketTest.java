package com.rerag.boot.telecom;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TelecomTicketTest {
    @Test void recognizeExplicitIntentAndOneWholeReferenceOnly() {
        assertTrue(TicketTool.requested("工单 f100 的状态"));
        assertEquals("F100",TicketTool.reference("工单 f100 的状态"));
        assertEquals("",TicketTool.reference("工单F100和F101"));
        assertEquals("",TicketTool.reference("工单F1001"));
        assertEquals("",TicketTool.reference("订单XS100"));
        assertFalse(TicketTool.requested("F100是设备型号吗"));
        assertFalse(TicketTool.requested("工单留存材料有哪些？"));
        assertFalse(TicketTool.requested(null));
    }
}
