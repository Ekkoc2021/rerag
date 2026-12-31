package com.rerag.boot.telecom;

import com.rerag.boot.iam.TenantDirectory.Session;
import com.rerag.boot.telecom.CaseBook.Ticket;
import com.rerag.boot.telecom.DispatchClient.Snapshot;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.rerag.boot.telecom.OperatorIndex.Scene.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelecomWorkStatusTest {
    private static final String SUBJECT = "海棠宽带 城区报修";
    private final Ticket open = new Ticket(SUBJECT,"F100","OPEN",3);
    private final Ticket cancelled = new Ticket(SUBJECT,"F100","CANCELLED",4);
    private final Session user = new Session("primary",1,"learner",false,false,null);
    private final CaseBook cases = mock(CaseBook.class);
    private final DispatchClient dispatch = mock(DispatchClient.class);
    private final WorkStatus service = new WorkStatus(cases,dispatch);

    @Test void ownershipAndScopeBeforeEgress() {
        when(cases.find(user,FIELD,"F100")).thenReturn(null,open,cancelled);
        assertEquals("NOT_AVAILABLE",service.resolve(user,FIELD,"F100",SUBJECT).outcome());
        assertEquals("NOT_AVAILABLE",service.resolve(user,FIELD,"F100","海棠宽带 乡镇报修").outcome());
        assertEquals("CANCELLED",service.resolve(user,FIELD,"F100",SUBJECT).outcome());
        verifyNoInteractions(dispatch);
    }

    @Test void rechecksAccessAndRevisionAfterNetworkWait() {
        when(cases.find(user,FIELD,"F100")).thenReturn(open,cancelled,open,null,open,
                new Ticket(SUBJECT,"F100","OPEN",5));
        when(dispatch.lookup(FIELD,"F100")).thenReturn(
                new Snapshot(true,"F100",FIELD,"BOOKED",4L,java.time.Instant.now().getEpochSecond()));
        for (String expected : List.of("CANCELLED","NOT_AVAILABLE","MANUAL")) {
            var result = service.resolve(user,FIELD,"F100",SUBJECT);
            assertEquals(expected,result.outcome());
            assertNull(result.dispatchRevision());
        }
    }

    @Test void rejectsStaleWrongFutureAndUnexpectedReplies() {
        for (var bad : List.of(
                new Snapshot(true,"F100",FIELD,"BOOKED",1L,69L),
                new Snapshot(true,"F100",FIELD,"BOOKED",1L,106L),
                new Snapshot(true,"F100",FIELD,"RENEWED",1L,100L),
                new Snapshot(true,"F100",SHOP,"RENEWED",1L,100L),
                new Snapshot(true,"F101",FIELD,"BOOKED",1L,100L),
                new Snapshot(true,"F100",FIELD,"BOOKED",0L,100L),
                new Snapshot(false,null,null,null,null,null))) {
            assertEquals("MANUAL",WorkStatus.reconcile(FIELD,open,bad,100).outcome());
        }
        var ok = new Snapshot(true,"F100",FIELD,"BOOKED",1L,100L);
        assertEquals("BOOKED",WorkStatus.reconcile(FIELD,open,ok,100).outcome());
    }
}
