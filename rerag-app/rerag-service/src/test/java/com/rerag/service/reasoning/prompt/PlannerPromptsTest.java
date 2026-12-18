package com.rerag.service.reasoning.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.retrieval.EvidenceQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlannerPromptsTest {

    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");
    private static final RequestScope SCOPE = new RequestScope(
            Map.of("product", "A", "region", "GE", "channel", "shop"), AS_OF, Set.of("retail"));

    @Test
    void longDelimiterRunsInTheQuestionDoNotAddPromptDelimiters() {
        String hostileQuestion = "A >>>>> B <<<<< C";

        String prompt = PlannerPrompts.user(hostileQuestion, SCOPE, List.of());

        assertThat(count(prompt, ">>>")).isEqualTo(2);
        assertThat(count(prompt, "<<<")).isEqualTo(2);
        assertThat(prompt).doesNotContain(hostileQuestion);
    }

    @Test
    void escapesAndTruncatesEveryScopeValueAsPromptData() {
        String hostileProduct = "P<<<1";
        String longRegion = "R".repeat(200);
        String hostileChannel = "shop>>>";
        String hostileSpace = "retail<<<";
        String hostileSupplementalProduct = "B<<<2";
        RequestScope scope = new RequestScope(Map.of("product", hostileProduct,
                "region", longRegion, "channel", hostileChannel), AS_OF, Set.of(hostileSpace));

        String prompt = PlannerPrompts.user("question", scope, List.of(
                new EvidenceQuery.Request("search", Map.of(
                        "product", hostileSupplementalProduct, "region", "GE", "channel", "shop"),
                        AS_OF, 5)));

        assertThat(prompt)
                .contains(PromptText.data(hostileProduct, 128))
                .contains(PromptText.data(longRegion, 128))
                .contains(PromptText.data(hostileChannel, 128))
                .contains(PromptText.data(hostileSpace, 128))
                .contains(PromptText.data(hostileSupplementalProduct, 128))
                .doesNotContain(hostileProduct, longRegion, hostileChannel, hostileSpace,
                        hostileSupplementalProduct);
    }

    @Test
    void systemPromptIsDomainNeutral() {
        assertThat(PlannerPrompts.system())
                .doesNotContain("产品")
                .doesNotContain("product");
    }

    private static int count(String text, String token) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(token, index)) >= 0) {
            count++;
            index += token.length();
        }
        return count;
    }
}
