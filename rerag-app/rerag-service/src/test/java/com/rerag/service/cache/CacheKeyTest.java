package com.rerag.service.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CacheKeyTest {

    private static final Instant AS_OF = Instant.parse("2026-06-01T10:15:30Z");
    private static final String PIPELINE = "pipeline-v1";

    @Test
    void normalizesQuestionWithNfkcCollapsedWhitespaceAndAsciiCaseFolding() {
        CacheKey key = key("  ＡＢＣ \t套餐\n  价格  ", "A", "GE", "shop", AS_OF, 0,
                Set.of("retail"));

        assertThat(key.question()).isEqualTo("abc 套餐 价格");
    }

    @Test
    void ignoresTheIterationOrderOfGrantedSpaces() {
        CacheKey first = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("retail", "private"));
        CacheKey second = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("private", "retail"));

        assertThat(first).isEqualTo(second);
        assertThat(first.grantedSpaces()).containsExactly("private", "retail");
    }

    @Test
    void keepsDifferentInstantsOnTheSameUtcDateSeparate() {
        CacheKey morning = key("价格", "A", "GE", "shop",
                Instant.parse("2026-06-01T00:00:01Z"), 0, Set.of("retail"));
        CacheKey evening = key("价格", "A", "GE", "shop",
                Instant.parse("2026-06-01T23:59:59Z"), 0, Set.of("retail"));

        assertThat(morning).isNotEqualTo(evening);
    }

    @Test
    void nanosecondDifferencesDoNotShare() {
        CacheKey first = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("retail"));
        CacheKey nextNanosecond = key("价格", "A", "GE", "shop", AS_OF.plusNanos(1), 0,
                Set.of("retail"));

        assertThat(first).isNotEqualTo(nextNanosecond);
    }

    @Test
    void separatesProductRegionAndChannel() {
        CacheKey base = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("retail"));

        assertThat(base).isNotEqualTo(key("价格", "B", "GE", "shop", AS_OF, 0,
                Set.of("retail")));
        assertThat(base).isNotEqualTo(key("价格", "A", "US", "shop", AS_OF, 0,
                Set.of("retail")));
        assertThat(base).isNotEqualTo(key("价格", "A", "GE", "online", AS_OF, 0,
                Set.of("retail")));
    }

    @Test
    void separatesKnowledgeEpochs() {
        CacheKey before = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("retail"));
        CacheKey after = key("价格", "A", "GE", "shop", AS_OF, 1, Set.of("retail"));

        assertThat(before).isNotEqualTo(after);
    }

    @Test
    void separatesPipelineVersions() {
        CacheKey first = key("价格", "A", "GE", "shop", AS_OF, 0, Set.of("retail"));
        CacheKey second = CacheKey.from(new ReasoningRequest("价格",
                        new RequestScope(Map.of("product", "A", "region", "GE", "channel", "shop"),
                                AS_OF, Set.of("retail"))), 0,
                "pipeline-v2").orElseThrow();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void requestsWithoutAnyDimensionsAreNotCacheable() {
        // Generic replacement for the old product-required rule: a scope with no dimensions at all
        // is too broad to cache, while any dimensioned generic scope is cacheable.
        ReasoningRequest request = new ReasoningRequest("价格",
                new RequestScope(Map.of(), AS_OF, Set.of("retail")));

        Optional<CacheKey> key = CacheKey.from(request, 0, PIPELINE);

        assertThat(key).isEmpty();
    }

    @Test
    void separatesGenericDimensionsAndKeepsThemSortedAndImmutable() {
        ReasoningRequest travel = new ReasoningRequest("餐费",
                new RequestScope(Map.of("city", "Tbilisi", "employeeLevel", "gold"), AS_OF,
                        Set.of("travel")));
        CacheKey base = CacheKey.from(travel, 0, PIPELINE).orElseThrow();
        CacheKey otherCity = CacheKey.from(new ReasoningRequest("餐费",
                new RequestScope(Map.of("city", "Batumi", "employeeLevel", "gold"), AS_OF,
                        Set.of("travel"))), 0, PIPELINE).orElseThrow();
        CacheKey otherLevel = CacheKey.from(new ReasoningRequest("餐费",
                new RequestScope(Map.of("city", "Tbilisi", "employeeLevel", "silver"), AS_OF,
                        Set.of("travel"))), 0, PIPELINE).orElseThrow();

        assertThat(base.dimensions()).isEqualTo(
                Map.of("city", "Tbilisi", "employeeLevel", "gold"));
        assertThat(new java.util.ArrayList<>(base.dimensions().keySet()))
                .containsExactly("city", "employeeLevel");
        assertThat(base).isNotEqualTo(otherCity).isNotEqualTo(otherLevel);
        assertThat(base.dimensions()).isEqualTo(Map.of("employeeLevel", "gold", "city", "Tbilisi"));
    }

    @Test
    void conversationKeysSeparateConversationAndContextFingerprintAndStayDistinctFromSingleTurn() {
        ReasoningRequest request = new ReasoningRequest("Rewritten Question",
                new RequestScope(Map.of("product", "A", "region", "GE", "channel", "shop"),
                        AS_OF, Set.of("retail")));
        CacheKey base = CacheKey.fromConversation(request, "conv-1", "fp-1", 0, PIPELINE)
                .orElseThrow();
        CacheKey same = CacheKey.fromConversation(request, "conv-1", "fp-1", 0, PIPELINE)
                .orElseThrow();
        CacheKey otherConversation = CacheKey.fromConversation(request, "conv-2", "fp-1", 0,
                PIPELINE).orElseThrow();
        CacheKey otherFingerprint = CacheKey.fromConversation(request, "conv-1", "fp-2", 0,
                PIPELINE).orElseThrow();
        CacheKey otherQuestion = CacheKey.fromConversation(new ReasoningRequest(
                "Other Question", request.scope()), "conv-1", "fp-1", 0, PIPELINE)
                .orElseThrow();
        CacheKey singleTurn = CacheKey.from(request, 0, PIPELINE).orElseThrow();

        assertThat(base.question()).isEqualTo("rewritten question");
        assertThat(base.conversationId()).isEqualTo("conv-1");
        assertThat(base.contextFingerprint()).isEqualTo("fp-1");
        assertThat(base).isEqualTo(same)
                .isNotEqualTo(otherConversation)
                .isNotEqualTo(otherFingerprint)
                .isNotEqualTo(otherQuestion)
                .isNotEqualTo(singleTurn);
        assertThat(singleTurn.conversationId()).isNull();
        assertThat(singleTurn.contextFingerprint()).isNull();
    }

    @Test
    void conversationIdAndFingerprintMustBeProvidedTogether() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CacheKey("q",
                List.of("retail"), Map.of("city", "Tbilisi"), AS_OF, 0, PIPELINE, "conv-1",
                null)).isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CacheKey("q",
                List.of("retail"), Map.of("city", "Tbilisi"), AS_OF, 0, PIPELINE, null,
                "fp-1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void conversationRequestsWithoutDimensionsAreNotCacheable() {
        ReasoningRequest request = new ReasoningRequest("follow up",
                new RequestScope(Map.of(), AS_OF, Set.of("retail")));

        assertThat(CacheKey.fromConversation(request, "conv-1", "fp-1", 0, PIPELINE))
                .isEmpty();
    }

    private static CacheKey key(String question, String productCode, String region,
                                String channel, Instant asOf, long epoch,
                                Set<String> grantedSpaces) {
        return CacheKey.from(new ReasoningRequest(question,
                new RequestScope(Map.of("product", productCode, "region", region,
                        "channel", channel), asOf, grantedSpaces)), epoch,
                PIPELINE).orElseThrow();
    }

    @Test
    void emptyContextFingerprintStillStaysScopedByConversationId() {
        String emptyFingerprint = com.rerag.service.context.ContextHashing.sha256Hex("");
        ReasoningRequest request = new ReasoningRequest("follow up",
                new RequestScope(Map.of("city", "Tbilisi"), AS_OF, Set.of("travel")));
        CacheKey first = CacheKey.fromConversation(request, "conv-1", emptyFingerprint, 0,
                PIPELINE).orElseThrow();
        CacheKey second = CacheKey.fromConversation(request, "conv-2", emptyFingerprint, 0,
                PIPELINE).orElseThrow();

        assertThat(first).isNotEqualTo(second);
        assertThat(first.contextFingerprint()).isEqualTo(emptyFingerprint);
    }
}
