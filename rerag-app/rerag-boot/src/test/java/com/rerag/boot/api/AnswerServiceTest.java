package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.reasoning.ReasoningGraph;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AnswerServiceTest {

    @Test
    void anEmptyGrantSetIsTreatedAsUnauthorized() {
        ReasoningGraph graph = mock(ReasoningGraph.class);
        UserGrantResolver resolver = userId -> Optional.of(Set.of());
        Clock clock = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC);
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(clock),
                new AnswerResponseMapper(), null, null, null, AnswerMetrics.disabled(), clock,
                new AnswerCacheProperties(null, "pipeline-v1"));
        AnswerRequest request = new AnswerRequest("A 套餐在营业厅办理多少钱？",
                Map.of("product", "A", "region", "GE", "channel", "shop"), null);

        assertThatThrownBy(() -> service.answer("alice", request))
                .isInstanceOf(UserNotAuthorizedException.class)
                .satisfies(failure -> assertThat(((UserNotAuthorizedException) failure).getCode())
                        .isEqualTo(UserNotAuthorizedException.ERROR_CODE));
        verifyNoInteractions(graph);
    }
}
