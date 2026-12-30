package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class LiveReliabilityTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ByteArrayOutputStream sink = new ByteArrayOutputStream();
    private final StreamingChat chat = new StreamingChat("https://example.org/v1","fixture","fixture",json);
    private final LiveTurn turn = new LiveTurn(LiveTurn.Mode.MAX, "alice", chat, json, sink);

    private static BufferedReader response(String finish, String usage) {
        return new BufferedReader(new StringReader("""
                data: {"model":"fixture","choices":[{"delta":{"reasoning_content":"unpublished"}}]}

                data: {"choices":[{"delta":{"content":"private-draft"},"finish_reason":"%s"}]}

                data: {"choices":[],"usage":%s}

                data: [DONE]

                """.formatted(finish, usage)));
    }

    private static final String RECEIPT = """
            {"prompt_tokens":101,"completion_tokens":13,"completion_tokens_details":{"reasoning_tokens":9}}""";

    @Test void lengthLimitAccountsLateUsageWithoutPublishingOrDoubleCounting() {
        assertThatThrownBy(() -> chat.read(response("length",RECEIPT),turn,0)).isInstanceOf(IOException.class);
        var stats = turn.stats();
        assertThat(stats.missingReceipt()).isFalse();
        assertThat(stats.attempts()).singleElement().satisfies(r -> {
            assertThat(r.result()).isEqualTo("LENGTH");
            assertThat(r.complete()).isTrue();
        });
        assertThat(stats.outputTokens()).isEqualTo(13);
        assertThat(stats.reasoningTokens()).isEqualTo(9);
        assertThat(stats.inputTokens()).isEqualTo(101);
        assertThat(sink.toString(StandardCharsets.UTF_8)).doesNotContain("unpublished","private-draft","event: delta");
    }

    @Test void missingUsageIsUnknownEvenWhenBackupSucceeds() {
        assertThatThrownBy(() -> chat.read(response("stop","null"),turn,0)).isInstanceOf(IOException.class);
        turn.fallback();
        turn.finishAttempt(turn.beginAttempt("BACKUP"),
                new LiveReceipts.Entry("BACKUP","OK",800,110,32,null,true));
        var stats = turn.stats();
        assertThat(stats.attempts()).hasSize(2);
        assertThat(stats.attempts().getFirst().input()).isNull();
        assertThat(stats.attempts().getFirst().result()).isEqualTo("MISSING_USAGE");
        assertThat(stats.outputTokens()).isEqualTo(32);
        assertThat(stats.missingReceipt()).isTrue();
        assertThat(stats.fallback()).isTrue();
    }

    @Test void observedThinkingWithoutConsistentDetailIsNeverACompleteReceipt() throws IOException {
        for (var detail : new String[]{"null", "0", "14", "-2"}) {
            var sample = new LiveTurn(LiveTurn.Mode.DEEP, "bob", chat, json, sink);
            chat.read(response("stop", RECEIPT.replace(":9}",":"+detail+"}")),sample,0);
            assertThat(sample.stats().missingReceipt()).isTrue();
            assertThat(sample.stats().outputTokens()).isEqualTo(13);
        }
    }

    @Test void failedBudgetIsSeparateFromRepairAndProviderOutage() {
        turn.reduce();
        assertThat(turn.stats().reduced()).isTrue();
        assertThat(turn.stats().fallback()).isFalse();
        assertThat(turn.stats().repair()).isFalse();
    }

    @Test void leaseKeyHasNoConcatenationAmbiguityOrAnonymousDeduplication() {
        var a = new AnswerRequest("q",Map.of(),null," ab ","c");
        var b = new AnswerRequest("q",Map.of(),null,"a","bc");
        assertThat(LiveLeases.operation(a)).isNotEqualTo(LiveLeases.operation(b));
        assertThat(LiveLeases.operation(a)).isEqualTo(LiveLeases.operation(
                new AnswerRequest("q",Map.of(),null,"ab"," c ")));
        assertThat(LiveLeases.operation(new AnswerRequest("q",Map.of(),null))).isNull();
    }

    @Test void peerCancellationOrExpiredLeaseFencesTheWrite() {
        var leases = mock(LiveLeases.class);
        doThrow(new CancellationException()).when(leases).commit(turn.id);
        turn.register("tenant",leases,null);
        assertThatThrownBy(turn::commit).isInstanceOf(CancellationException.class);
        assertThat(sink.size()).isZero();
    }

    @Test void commitCanBeCheckedTwiceWithoutRenewingOrReopening() {
        var leases = mock(LiveLeases.class);
        turn.register("tenant",leases,null);
        turn.commit();
        turn.commit();
        assertThat(turn.cancel()).isFalse();
        verify(leases,times(1)).commit(turn.id);
    }
}
