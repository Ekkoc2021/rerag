package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.ObjectMapper;

class LiveTurnTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ByteArrayOutputStream pipe = new ByteArrayOutputStream();
    private final StreamingChat chat = new StreamingChat("https://example.org/v1", "fixture", "model", json);

    private LiveTurn turn() {
        return new LiveTurn(LiveTurn.Mode.DEEP, "actor", chat, json, pipe);
    }

    @Test void providerOnlyGetsTheSelectedEffortAndBoundedBudget() {
        for (var mode : LiveTurn.Mode.values()) {
            var body = chat.payload(new Prompt("question"), mode);
            assertThat(body.get("stream")).isEqualTo(true);
            assertThat(body.get("thinking").toString()).contains(mode == LiveTurn.Mode.FAST ? "disabled" : "enabled");
            if (mode == LiveTurn.Mode.FAST) assertThat(body).doesNotContainKey("reasoning_effort");
            else assertThat(body.get("reasoning_effort")).isEqualTo(mode == LiveTurn.Mode.MAX ? "max" : "high");
            assertThat(body.get("max_tokens")).isEqualTo(switch (mode) {
                case FAST -> 2048; case DEEP -> 2560; case MAX -> 3072;
            });
        }
    }

    @Test void correctionReusesEvidenceWithoutSpendingAnotherDeepBudget() {
        try (var t = turn()) {
            assertThat(t.nextGeneration()).isEqualTo(LiveTurn.Mode.DEEP);
            assertThat(t.stats().repair()).isFalse();
            assertThat(t.nextGeneration()).isEqualTo(LiveTurn.Mode.FAST);
            t.missingUsage();
            assertThat(t.stats().mode()).isEqualTo(LiveTurn.Mode.DEEP);
            assertThat(t.stats().repair()).isTrue();
            assertThat(t.stats().missingReceipt()).isTrue();
        }
    }

    private static final String PROVIDER = """
            data: {"model":"model","choices":[{"delta":{"reasoning_content":"private-thinking"}}]}

            data: {"model":"model","choices":[{"delta":{"content":"private-draft"}}]}

            data: {"choices":[{"finish_reason":"stop"}],"usage":{"prompt_tokens":30,"completion_tokens":7,"completion_tokens_details":{"reasoning_tokens":4}}}

            data: [DONE]

            """;

    @Test void noProviderTextOrAuditFieldsBeforeOrAfterVerifiedRelease() throws IOException {
        try (var t = turn()) {
            var draft = chat.read(new BufferedReader(new StringReader(PROVIDER)), t, 0);
            assertThat(draft.getResult().getOutput().getText()).isEqualTo("private-draft");
            assertThat(t.stats().reasoningTokens()).isEqualTo(4);
            assertThat(t.stats().thought()).isTrue();
            assertThat(pipe.toString(StandardCharsets.UTF_8)).doesNotContain("delta","private-");
            t.release(new AnswerResponse("ANSWER_READY", "12345🌊确认[1]",
                    List.of(new AnswerResponse.Citation("doc:1", 1, "L1", "确认")), null, null, false,
                    null, 1, false, "t", "private-original", "private-refusal"));
        }
        String stream = pipe.toString(StandardCharsets.UTF_8);
        assertThat(stream).contains("event: delta","12345🌊","event: final").doesNotContain("private-", "�");
        assertThat(stream.indexOf("publish")).isLessThan(stream.indexOf("event: delta"));
    }

    @Test void refusalDoesNotStreamAnyText() {
        try (var t = turn()) {
            t.release(new AnswerResponse("REFUSED", null, List.of(), "NO_EVIDENCE", null,
                    false, null, 1, false, "t", null, null));
            assertThat(pipe.toString(StandardCharsets.UTF_8)).contains("REFUSED").doesNotContain("delta");
        }
    }

    @Test void unknownCitationStateCannotBePublished() {
        try (var t = turn()) {
            assertThatThrownBy(() -> t.release(new AnswerResponse("ANSWER_READY","draft",List.of(),null,null,
                    false,null,1,false,"t",null,null))).isInstanceOf(IllegalStateException.class);
            assertThat(pipe.size()).isZero();
        }
    }

    @Test void truncatedUpstreamOrBudgetExhaustionFailsClosed() {
        for (String input : List.of(PROVIDER.replace("data: [DONE]", ""), PROVIDER.replace("stop","length"))) {
            try (var t = turn()) {
                assertThatThrownBy(() -> chat.read(new BufferedReader(new StringReader(input)), t, 0))
                        .isInstanceOf(IOException.class);
            }
        }
        assertThat(pipe.toString(StandardCharsets.UTF_8)).doesNotContain("private-", "delta");
    }

    @Test void cancelAbortsTheModelAndPreventsCommit() {
        try (var t = turn()) {
            var closed = new AtomicBoolean();
            t.onAbort(() -> closed.set(true));
            assertThat(t.cancel()).isTrue();
            assertThat(closed).isTrue();
            assertThatThrownBy(t::commit).isInstanceOf(CancellationException.class);
        }
        try (var t = turn()) {
            t.commit();
            assertThat(t.cancel()).isFalse();
        }
    }
}
