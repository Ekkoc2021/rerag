package com.rerag.boot.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelCircuitTest {
    @Test void aLateSuccessCannotCloseAnOpenCircuitAndOnlyOneProbeWins() {
        var clock = new AtomicLong();
        var circuit = new ModelCircuit(clock::get, Duration.ofNanos(10));
        long late = circuit.acquire();
        for (int i = 0; i < 4; i++) circuit.finish(circuit.acquire(),false);
        circuit.finish(late,true);
        assertEquals(-1,circuit.acquire());
        clock.set(10);
        var probes = IntStream.range(0,20).parallel().mapToLong(i -> circuit.acquire()).filter(t -> t >= 0).toArray();
        assertEquals(1,probes.length);
        assertEquals(ModelCircuit.State.HALF_OPEN,circuit.state());
        circuit.finish(probes[0],false);
        assertEquals(-1,circuit.acquire());
        clock.set(20);
        circuit.finish(circuit.acquire(),true);
        assertEquals(ModelCircuit.State.CLOSED,circuit.state());
        assertTrue(circuit.acquire() >= 0);
    }

    @Test void backupIsScopedAndNeverRetriesAgainOnFailure() {
        var primary = mock(ChatModel.class);
        var secondary = mock(SecondaryChat.class);
        var observer = mock(ModelControl.Observer.class);
        var prompt = new Prompt("hi");
        when(primary.call(prompt)).thenThrow(new IllegalStateException());
        when(secondary.enabled()).thenReturn(true);
        when(secondary.answer(prompt)).thenThrow(new IllegalStateException());
        var guard = new ModelControl.Controlled(primary,mock(JdbcTemplate.class),new SimpleMeterRegistry(),"",secondary);
        assertThrows(IllegalStateException.class,() -> guard.call(prompt));
        verifyNoInteractions(secondary);
        assertThrows(IllegalStateException.class,() -> guard.call(prompt,observer));
        verify(observer).fallback();
        verify(secondary,times(1)).answer(prompt);
    }
}
