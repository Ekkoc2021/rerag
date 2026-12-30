package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import com.rerag.boot.api.UsageReconciliation.Line;
import com.rerag.boot.api.UsageReconciliation.Statement;
import com.rerag.service.reasoning.model.CourseResponse;
import com.rerag.service.reasoning.prompt.AnswerPrompts;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class ReconciliationTest {
    private final StreamingChat chat = new StreamingChat("https://example.org/v1","fixture","fixture",new ObjectMapper());
    private final Line valid = new Line("job-1","model",30,12,11,new BigDecimal("0.0301234"),"CNY");

    @Test void preserveEvidenceAndOnlyReviewTheExactCourseSuffix() {
        String format = new BeanOutputConverter<>(CourseResponse.class).getFormat();
        String data = "<<<data " + format + ">>> unrelated text";
        var prompt = new Prompt(List.of(new SystemMessage(AnswerPrompts.course()), new UserMessage(data+"\n\n"+format)));
        var payload = chat.payload(prompt, LiveTurn.Mode.MAX);
        assertThat(payload.get("reasoning_effort")).isEqualTo("max");
        assertThat(StreamingChat.reviewable(prompt)).isTrue();
        assertThat(StreamingChat.reviewable(new Prompt(data))).isFalse();
        var review = chat.audit(prompt,"private candidate");
        assertThat(chat.payload(review,LiveTurn.Mode.MAX).get("max_tokens")).isEqualTo(1408);
        assertThat(chat.payload(prompt,LiveTurn.Mode.MAX).get("max_tokens")).isEqualTo(3072);
        assertThat(review.getInstructions()).hasSize(2);
        String evidence = new ObjectMapper().readTree(review.getInstructions().getLast().getText()).path("evidence").asString();
        assertThat(evidence).isEqualTo(data+"\n\n");
        assertThat(chat.payload(review,LiveTurn.Mode.MAX).get("reasoning_effort")).isEqualTo("max");
        assertThat(chat.payload(prompt,LiveTurn.Mode.DEEP).get("messages").toString()).contains(data+"\n\n"+format);
    }

    @Test void sortBeforeAcquiringLocksAndRejectDuplicates() {
        var other = new Line("job-0","model",4,0,null,null,null);
        assertThat(UsageReconciliation.validate(new Statement("weekly",List.of(valid,other)))).containsExactly(other,valid);
        invalid(new Statement("weekly",List.of(valid,valid)));
        invalid(new Statement("weekly",java.util.Collections.nCopies(201,valid)));
    }

    @Test void inconsistentObservationsAreNotMoney() {
        invalid(new Statement("bad\nid",List.of(valid)));
        invalid(new Statement("test",List.of()));
        invalid(new Statement("a",List.of(new Line("a","m",1,2,3,null,null))));
        invalid(new Statement("a",List.of(new Line("a","m",1,2,null,BigDecimal.ONE,null))));
        invalid(new Statement("a",List.of(new Line("a","m",1,2,null,new BigDecimal("1e-11"),"CNY"))));
        invalid(new Statement("a",List.of(new Line("a","m",1,2,null,new BigDecimal("-1"),"CNY"))));
        invalid(new Statement("a",List.of(new Line("a","m",null,2,null,null,null))));
    }

    @Test void onlyClassifyInterruptedDatabaseConnectionsAsRetryable() {
        for (String state : List.of("08006","57P01","57P02","57P03"))
            assertThat(LabAccess.databaseUnavailable(new RuntimeException(new java.sql.SQLException("",state)))).isTrue();
        assertThat(LabAccess.databaseUnavailable(new java.sql.SQLException("","23505"))).isFalse();
        assertThat(LabAccess.databaseUnavailable(new IllegalStateException())).isFalse();
    }

    @Test void parallelAssessmentsHaveReferencesAndCountTokensOnce() throws Exception {
        var dir = mock(LiveLeases.class);
        var ledger = mock(LiveReceipts.class);
        var live = new LiveTurn(LiveTurn.Mode.MAX,"test",chat,new ObjectMapper(),new ByteArrayOutputStream());
        live.register("tenant",dir,ledger);
        var primary = mock(ChatModel.class);
        var guard = new ModelControl.Controlled(primary,mock(JdbcTemplate.class),new SimpleMeterRegistry(),"");
        var observer = new ModelControl.Observer() {
            @Override public LiveTurn accounting() { return live; }
            @Override public void invoked(String model, Integer input, Integer output) { live.usage(input,output); }
        };
        when(primary.call(any(Prompt.class))).thenAnswer(args -> {
            var prompt = args.getArgument(0,Prompt.class);
            var receipt = ChatResponseMetadata.builder().id(prompt.getInstructions().getFirst().getText())
                    .model("test").usage(new DefaultUsage(17,3)).build();
            return new ChatResponse(List.of(),receipt);
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = List.of("job-1","job-2").stream().map(id -> pool.submit(() -> {
                assertThat(LiveTurn.current()).isNull();
                return guard.call(new Prompt(id),observer);
            })).toList();
            for (var call : calls) assertThat(call.get()).isNotNull();
        }
        verify(ledger).identify(any(),eq("test"),eq("job-1"));
        verify(ledger).identify(any(),eq("test"),eq("job-2"));
        verify(ledger,times(2)).close(any(),argThat(e -> e.route().equals("AUX") && e.complete()));
        assertThat(live.stats().inputTokens()).isEqualTo(34);
        assertThat(live.stats().outputTokens()).isEqualTo(6);
        assertThat(live.stats().attempts()).isEmpty();
    }

    @Test void oldClientsRecognizeReviewAsReflectionAndNeverSeeAPublishEvent() {
        var data = new ByteArrayOutputStream();
        var live = new LiveTurn(LiveTurn.Mode.MAX,"test",chat,new ObjectMapper(),data);
        live.stage("audit");
        live.stage("audit_rejected");
        assertThat(data.toString(StandardCharsets.UTF_8))
                .contains("\"stage\":\"reflect\"","\"detail\":\"audit_rejected\"")
                .doesNotContain("publish","event: delta");
    }

    private static void invalid(Statement s) {
        assertThatThrownBy(()->UsageReconciliation.validate(s)).isInstanceOf(ResponseStatusException.class);
    }
}
