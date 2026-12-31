package com.rerag.boot.api;

import static com.rerag.boot.api.ModelAdmission.Lane.*;
import static com.rerag.boot.api.ModelAdmission.Provider.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ModelAdmissionTest {
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private ModelAdmission node(int parallel, int requests, int tokens) {
        return new ModelAdmission(db, new DataSourceTransactionManager(source), meters,
                "operator", parallel, 1, 1, requests, tokens, 100);
    }

    @Test void twoNodesOnlyOnePermitEvenWithSimultaneousAcquisition() throws Exception {
        var a = node(1, 100, 1000);
        var b = node(1, 100, 1000);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = List.of(a, b).stream().map(instance -> pool.submit(() -> {
                start.await();
                try {
                    return instance.reserve(PRIMARY, ONLINE, 100);
                } catch (ModelAdmission.Denied denial) {
                    assertEquals("Model admission: busy", denial.getReason());
                    return null;
                }
            })).toList();
            start.countDown();
            int acquired = 0;
            ModelAdmission.Reservation holder = null;
            for (var task : tasks) {
                var value = task.get(5, TimeUnit.SECONDS);
                if (value != null) {
                    acquired++;
                    holder = value;
                }
            }
            assertEquals(1, acquired);
            assertNotNull(holder);
            holder.close();
            b.reserve(PRIMARY, ONLINE, 100).close();
        }
    }

    @Test void laneExhaustionLeavesCapacityForOnlineAndSeparateProvider() {
        var a = node(3, 100, 1000);
        var b = node(3, 100, 1000);
        try (var deep = a.reserve(PRIMARY, DEEP, 100);
             var scoring = a.reserve(PRIMARY, BACKGROUND, 100)) {
            assertThrows(ModelAdmission.Denied.class, () -> b.reserve(PRIMARY, DEEP, 1));
            assertThrows(ModelAdmission.Denied.class, () -> b.reserve(PRIMARY, BACKGROUND, 1));
            b.reserve(PRIMARY, ONLINE, 100).close();
            b.reserve(SECONDARY, BACKGROUND, 100).close();
        }
    }

    @Test void completeUsageRefundsDifferenceButMissingUsageKeepsReservation() {
        var a = node(2, 10, 300);
        var b = node(2, 10, 300);
        try (var first = a.reserve(PRIMARY, ONLINE, 295)) {
            first.receipt(20, 30);
        }
        try (var second = b.reserve(PRIMARY, ONLINE, 250)) {
            second.receipt(1, null);
        }
        var denied = assertThrows(ModelAdmission.Denied.class, () -> a.reserve(PRIMARY, ONLINE, 1));
        assertEquals("Model admission: tpm", denied.getReason());
        assertEquals(1, meters.get("rerag.model.settled").tag("outcome", "missing").counter().count());
        assertEquals(1, db.queryForObject("select count(*) from model_reservation where actual is null", Integer.class));
    }

    @Test void requestsExpireAndCrashedNodeReleasesItsLease() {
        var gate = node(2, 1, 300);
        gate.reserve(PRIMARY, ONLINE, 100); // Process disappears.
        var denied = assertThrows(ModelAdmission.Denied.class, () -> gate.reserve(PRIMARY, ONLINE, 1));
        assertEquals("Model admission: rpm", denied.getReason());
        db.update("update model_reservation set started = dateadd('second', -121, current_timestamp)");
        gate.reserve(PRIMARY, ONLINE, 100).close();
        assertEquals(1, db.queryForObject("select count(*) from model_reservation", Integer.class));
    }

    @Test void rejectedCallsNeverReachProviderOrTripCircuitAndOutputIsBounded() {
        var model = mock(ChatModel.class);
        var backup = mock(SecondaryChat.class);
        when(backup.enabled()).thenReturn(true);
        var response = new ChatResponse(List.of(), ChatResponseMetadata.builder()
                .model("fixture").usage(new DefaultUsage(7, 11)).build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertEquals(100, prompt.getOptions().getMaxTokens());
            return response;
        });
        var gate = node(1, 10, 2000);
        var client = new ModelControl.Controlled(model, db, meters, "", backup, gate, 2);
        var observer = mock(ModelControl.Observer.class);
        var prompt = new Prompt("光猫 LOS 红灯");
        try (var occupied = gate.reserve(PRIMARY, ONLINE, 100)) {
            for (int i = 0; i < 6; i++)
                assertThrows(ModelAdmission.Denied.class, () -> client.call(prompt, observer));
        }
        verify(model, never()).call(any(Prompt.class));
        verify(backup, never()).answer(any(Prompt.class));
        assertSame(response, client.call(prompt, observer));
        verify(model, times(1)).call(any(Prompt.class));
        assertEquals(18, db.queryForObject("select actual from model_reservation where actual is not null", Integer.class));
    }

    @Test void primaryFailureAndExternalBackupHaveSeparateReservations() {
        var model = mock(ChatModel.class);
        var backup = mock(SecondaryChat.class);
        when(backup.enabled()).thenReturn(true);
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("timeout"));
        var response = new ChatResponse(List.of(), ChatResponseMetadata.builder()
                .model("standby").usage(new DefaultUsage(30, 5)).build());
        when(backup.answer(any(Prompt.class))).thenReturn(response);
        var client = new ModelControl.Controlled(model, db, meters, "", backup, node(1, 1, 3000), 1);
        var observer = mock(ModelControl.Observer.class);
        assertSame(response, client.call(new Prompt("套餐生效日期"), observer));
        verify(observer).fallback();
        assertEquals(2, db.queryForObject("select count(*) from model_reservation where not active", Integer.class));
        assertEquals(35, db.queryForObject("select actual from model_reservation where account='operator-SECONDARY'", Integer.class));
        assertNull(db.queryForObject("select actual from model_reservation where account='operator-PRIMARY'", Long.class));
    }

    @Test void unavailableLedgerFailsClosedWithoutRetryingProvider() {
        var gate = node(1, 10, 2000);
        db.execute("drop table model_reservation");
        var denial = assertThrows(ModelAdmission.Denied.class, () -> gate.reserve(PRIMARY, ONLINE, 1));
        assertEquals(503, denial.getStatusCode().value());
    }

    @Test void streamingAndSemanticJudgeRejectBeforeOpeningNetworkConnections() {
        var gate = node(2, 10, 1);
        var json = new tools.jackson.databind.ObjectMapper();
        var stream = new StreamingChat("https://example.invalid/v1", "fixture", "model", json);
        var judge = new SecondaryChat(json, "fixture", "model", true);
        org.springframework.test.util.ReflectionTestUtils.setField(stream, "admission", gate);
        org.springframework.test.util.ReflectionTestUtils.setField(judge, "admission", gate);
        try (var turn = new LiveTurn(LiveTurn.Mode.MAX, "operator", stream, json, new java.io.ByteArrayOutputStream())) {
            var denied = assertThrows(ModelAdmission.Denied.class, () -> stream.call(new Prompt("专线告警"), turn));
            assertEquals("Model admission: tpm", denied.getReason());
        }
        assertThrows(ModelAdmission.Denied.class, () -> judge.grade("system", "data"));
        assertEquals(0, db.queryForObject("select count(*) from model_reservation", Integer.class));
    }

    @Test void skippedHalfOpenProbeDoesNotLockCircuitOrResetFailures() {
        var now = new java.util.concurrent.atomic.AtomicLong();
        var gate = new ModelCircuit(now::get, java.time.Duration.ofNanos(5));
        for (int i = 0; i < 4; i++) gate.finish(gate.acquire(), false);
        now.set(6);
        long ticket = gate.acquire();
        gate.abandon(ticket);
        assertEquals(ModelCircuit.State.OPEN, gate.state());
        assertTrue(gate.acquire() > ticket);
    }
}
