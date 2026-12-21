package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContextAssemblerTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    private static ContextProperties properties(int recentMessages, int recentTokens,
                                                int summaryMax, int recallMax, int totalMax) {
        return new ContextProperties(true, "local", recentMessages, recentTokens, 1500,
                summaryMax, totalMax, true, 3, recallMax, true, false, null);
    }

    private static ContextItem item(String id, ContextSource source, long seq, String text,
                                    int tokens, int priority) {
        return new ContextItem(id, source, seq, source == ContextSource.SUMMARY
                ? "SUMMARY" : "USER", text, tokens, priority, "local",
                NOW.plusSeconds(seq));
    }

    @Test
    void deduplicatesByIdPreferringRecentOverRecalled() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 1200, 400, 300, 2000));
        ContextItem recalled = item("msg-1", ContextSource.RECALLED, 1, "old", 2, 60);
        ContextItem recent = item("msg-1", ContextSource.RECENT, 5, "latest", 2, 100);

        ContextBundle bundle = assembler.assemble(List.of(recalled, recent), null);

        assertThat(bundle.items()).singleElement().satisfies(selected -> {
            assertThat(selected.source()).isEqualTo(ContextSource.RECENT);
            assertThat(selected.text()).isEqualTo("latest");
            assertThat(selected.seq()).isEqualTo(5L);
        });
        assertThat(bundle.strategy()).isEqualTo("recent");
    }

    @Test
    void recentWindowKeepsNewestMessagesWithinCountAndTokenBudgetsInChronologicalOrder() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(3, 25, 400, 300, 2000));
        List<ContextItem> items = List.of(
                item("m1", ContextSource.RECENT, 1, "一", 10, 100),
                item("m2", ContextSource.RECENT, 2, "二", 10, 100),
                item("m3", ContextSource.RECENT, 3, "三", 10, 100),
                item("m4", ContextSource.RECENT, 4, "四", 10, 100));

        ContextBundle bundle = assembler.assemble(items, null);

        assertThat(bundle.items()).extracting(ContextItem::seq).containsExactly(3L, 4L);
        assertThat(bundle.totalTokens()).isEqualTo(20);
    }

    @Test
    void recentWindowStopsAtFirstMessageThatDoesNotFitToKeepContiguousHistory() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(10, 25, 400, 300, 2000));
        List<ContextItem> items = List.of(
                item("m1", ContextSource.RECENT, 1, "一", 5, 100),
                item("m2", ContextSource.RECENT, 2, "二", 20, 100),
                item("m3", ContextSource.RECENT, 3, "三", 15, 100));

        ContextBundle bundle = assembler.assemble(items, null);

        assertThat(bundle.items()).extracting(ContextItem::seq).containsExactly(3L);
    }

    @Test
    void trimsLowerPrioritySourcesFirstWhenTotalBudgetIsExhausted() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 10, 15, 10, 25));
        List<ContextItem> items = List.of(
                item("ext", ContextSource.EXTERNAL, 1, "外", 10, 40),
                item("rec", ContextSource.RECALLED, 2, "召", 10, 60),
                item("sum", ContextSource.SUMMARY, 1, "摘", 10, 80),
                item("recent", ContextSource.RECENT, 3, "近", 10, 100));

        ContextBundle bundle = assembler.assemble(items, "summary-v1");

        assertThat(bundle.items()).extracting(ContextItem::source)
                .containsExactly(ContextSource.RECENT, ContextSource.SUMMARY);
        assertThat(bundle.totalTokens()).isEqualTo(20);
        assertThat(bundle.strategy()).isEqualTo("recent+summary");
    }

    @Test
    void enforcesPerSourceBudgetsForSummaryAndRecall() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 10, 5, 5, 100));
        List<ContextItem> items = List.of(
                item("sum", ContextSource.SUMMARY, 1, "摘要很长", 10, 80),
                item("rec-1", ContextSource.RECALLED, 2, "召回一", 3, 60),
                item("rec-2", ContextSource.RECALLED, 3, "召回二", 3, 60),
                item("recent", ContextSource.RECENT, 4, "最近", 2, 100));

        ContextBundle bundle = assembler.assemble(items, null);

        assertThat(bundle.items()).extracting(ContextItem::id)
                .containsExactly("recent", "rec-1");
        assertThat(bundle.strategy()).isEqualTo("recent+recall");
    }

    @Test
    void fingerprintIsDeterministicForSameSelectedContextAndChangesWithIdentity() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 1200, 400, 300, 2000));
        List<ContextItem> first = List.of(
                item("m1", ContextSource.RECENT, 1, "hello", 2, 100),
                item("rec-1", ContextSource.RECALLED, 3, "old", 1, 60));
        List<ContextItem> reordered = List.of(first.get(1), first.get(0));

        ContextBundle a = assembler.assemble(first, "s1");
        ContextBundle b = assembler.assemble(first, "s1");
        ContextBundle c = assembler.assemble(reordered, "s1");
        ContextBundle differentSummary = assembler.assemble(first, "s2");
        ContextBundle differentProvider = assembler.assemble(
                List.of(item("m1", ContextSource.RECENT, 1, "hello", 2, 100),
                        new ContextItem("rec-1", ContextSource.RECALLED, 3L, "USER", "old", 1,
                                60, "other", NOW)), "s1");
        ContextBundle differentText = assembler.assemble(
                List.of(item("m1", ContextSource.RECENT, 1, "changed", 2, 100)), "s1");

        assertThat(a.contextFingerprint()).isEqualTo(b.contextFingerprint())
                .isEqualTo(c.contextFingerprint());
        assertThat(a.contextFingerprint()).isNotEqualTo(differentSummary.contextFingerprint())
                .isNotEqualTo(differentProvider.contextFingerprint())
                .isNotEqualTo(differentText.contextFingerprint());
        assertThat(a.contextFingerprint()).matches("[0-9a-f]{64}");
    }

    @Test
    void untrustedLowTokenEstimateCannotBypassBudget() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 1200, 400, 300, 2000));
        String text = "长".repeat(4000);
        List<ContextItem> items = new java.util.ArrayList<>();
        for (int index = 0; index < 20; index++) {
            items.add(item("spoof-" + index, ContextSource.EXTERNAL, index, text, 1, 40));
        }

        ContextBundle bundle = assembler.assemble(items, null);

        assertThat(bundle.totalTokens()).isLessThanOrEqualTo(2000);
        assertThat(bundle.items()).isEmpty();
    }

    @Test
    void skipsBlankTextItemsAndSupportsDegradedMetadata() {
        ContextAssembler assembler = new ContextAssembler(new CharBasedTokenEstimator(),
                properties(6, 1200, 400, 300, 2000));

        ContextBundle bundle = assembler.assemble(
                List.of(item("blank", ContextSource.RECENT, 1, "   ", 0, 100)),
                "s1", true, "provider_unavailable");

        assertThat(bundle.items()).isEmpty();
        assertThat(bundle.degraded()).isTrue();
        assertThat(bundle.degradedReason()).isEqualTo("provider_unavailable");
        assertThat(bundle.totalTokens()).isZero();
        assertThat(bundle.strategy()).isEqualTo("empty");
        assertThat(bundle.summaryVersion()).isEqualTo("s1");
    }
}
