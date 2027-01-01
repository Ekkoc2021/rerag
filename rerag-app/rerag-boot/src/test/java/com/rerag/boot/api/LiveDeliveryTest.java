package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.conversation.ConversationStore;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class LiveDeliveryTest {
    private final ObjectMapper json = new ObjectMapper();

    private AnswerResponse answer(String text) {
        return new AnswerResponse("ANSWER_READY", text, List.of(new AnswerResponse.Citation("d", 1, "L1", "证据")),
                null, null, false, null, 1, false, "trace", "private-draft", null);
    }

    @Test void cursorReturnsOnlyMissingTrustedBytes() {
        var answer = answer("12345🌊后半段");
        var frames = LivePublication.verified(json, 7, answer, Map.of("answer", answer));
        assertThat(frames.last()).isEqualTo(9);
        assertThat(new String(frames.after(7), StandardCharsets.UTF_8))
                .startsWith("id: 8\nevent: delta").contains("后半段", "id: 9\nevent: final")
                .doesNotContain("id: 7", "private-draft", "�");
        assertThat(new String(frames.after(8), StandardCharsets.UTF_8)).startsWith("id: 9\nevent: final");
        for (int invalid : new int[]{-1, 6, 9, 10}) {
            assertThatThrownBy(() -> frames.after(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void sentenceBoundariesProtectSupplementaryCharacters() {
        assertThat(LivePublication.boundary("问题已确认。等待处理",0)).isEqualTo(6);
        assertThat(LivePublication.boundary("光猫待检查🌊网络",0)).isEqualTo(7);
        assertThat(LivePublication.boundary("一二三四五六。光纤",6)).isEqualTo(7);
    }

    @Test void noUnboundedOrUnverifiedOutput() {
        assertThatThrownBy(() -> LivePublication.verified(json, 1, answer(""), Map.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> LivePublication.verified(json, 1, answer("A"), "A".repeat(LivePublication.MAX_BYTES)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void pausesOnBackpressureAndReleasesPermitExactlyOnceOnTimeout() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var out = mock(ServletOutputStream.class);
        var async = mock(AsyncContext.class);
        when(request.startAsync(request, response)).thenReturn(async);
        when(response.getOutputStream()).thenReturn(out);
        var slots = new Semaphore(0);
        var delivery = new LiveDelivery(slots);
        byte[] payload = new byte[4097];
        delivery.send(request, response, payload);
        delivery.releaseIfSynchronous();
        when(out.isReady()).thenReturn(true, false);
        delivery.onWritePossible();
        verify(out).write(payload, 0, 4096);
        verify(out, never()).write(payload, 4096, 1);
        assertThat(slots.availablePermits()).isZero();
        delivery.onTimeout(null);
        delivery.onComplete(null);
        delivery.onWritePossible();
        verify(async).setTimeout(5000);
        verify(async).complete();
        assertThat(slots.availablePermits()).isOne();
    }

    @Test void bindsScopeToRequestAndChecksHistoryBeforeReadingFrames() {
        var store = mock(ConversationStore.class);
        var db = mock(JdbcTemplate.class);
        var replay = new LiveReplay(db, json, Optional.of(store), mock(TenantDirectory.class));
        var user = new TenantDirectory.Session("t", 1, "alice", false, false, null);
        var body = new AnswerRequest("q", Map.of(), null, "room", "request");
        var scope = replay.scope(user, body, "FAST", false);
        assertThat(replay.scope(user, body, "FAST", true)).isNull();
        assertThat(replay.scope(user, new AnswerRequest("q", Map.of(), null), "FAST", false)).isNull();
        assertThat(scope.fingerprint()).isNotEqualTo(replay.scope(user, body, "MAX", false).fingerprint());
        clearInvocations(db);
        assertThatThrownBy(() -> replay.resume(scope, UUID.randomUUID().toString(), "4"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        verify(store).findByIdAndOwner("room", "alice");
        assertThatThrownBy(() -> replay.resume(scope, null, "4"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        verifyNoInteractions(db);
    }
}
