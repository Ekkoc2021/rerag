package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.rerag.service.reasoning.ReasoningGraph;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AnswerServiceTest {

    @Test
    void anEmptyGrantSetIsTreatedAsUnauthorized() {
        ReasoningGraph graph = mock(ReasoningGraph.class);
        UserGrantResolver resolver = userId -> Optional.of(Set.of());
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(Clock.fixed(
                        Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC)),
                new AnswerResponseMapper());
        AnswerRequest request = new AnswerRequest("A 套餐在营业厅办理多少钱？", "A", "GE", "shop", null);

        assertThatThrownBy(() -> service.answer("alice", request))
                .isInstanceOf(UserNotAuthorizedException.class)
                .satisfies(failure -> assertThat(((UserNotAuthorizedException) failure).getCode())
                        .isEqualTo(UserNotAuthorizedException.ERROR_CODE));
        verifyNoInteractions(graph);
    }
}
