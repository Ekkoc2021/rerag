package com.rerag.service.context;

import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Local context orchestration: loads recent messages after the summary floor, optionally
 * re-recalls older messages (fail-open), assembles a bounded bundle, and runs post-turn compaction
 * when configured trigger thresholds are crossed. Compression failures fall back to the sliding
 * window and are reported as degraded statistics without failing the answer.
 */
public final class ContextManager {

    static final int COMPRESSION_SCAN_LIMIT = 1_000;
    public static final String DEGRADED_RECALL_FAILED = "recall_failed";

    private final ConversationStore store;
    private final ContextRetriever retriever;
    private final ContextCompressor compressor;
    private final ContextAssembler assembler;
    private final TokenEstimator estimator;
    private final ContextProperties properties;
    private final SlidingWindowCompressor slidingWindow;

    public ContextManager(ConversationStore store, ContextRetriever retriever,
                          ContextCompressor compressor, ContextAssembler assembler,
                          TokenEstimator estimator, ContextProperties properties) {
        this.store = Objects.requireNonNull(store, "store");
        this.retriever = retriever;
        this.compressor = compressor;
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.slidingWindow = new SlidingWindowCompressor(estimator);
    }

    /** Bundle plus recall/degradation facts used by the answer metrics. */
    public record LoadedContext(ContextBundle bundle, boolean recallAttempted,
                                boolean recallFailed, int recalledCount) {
    }

    /** Post-turn compaction facts used by the answer metrics. */
    public record CompactionResult(boolean triggered, boolean attempted, boolean failed,
                                   boolean saved, ConversationSummary summary) {

        static CompactionResult notTriggered() {
            return new CompactionResult(false, false, false, false, null);
        }
    }

    public LoadedContext load(Conversation conversation, String question) {
        Objects.requireNonNull(conversation, "conversation");
        String conversationId = conversation.conversationId();
        if (!properties.enabled()) {
            List<ContextItem> none = List.of();
            return new LoadedContext(assembler.assemble(none, null, false, null),
                    false, false, 0);
        }
        ConversationSummary summary = store.getSummary(conversationId)
                .filter(value -> value.summary() != null && !value.summary().isBlank())
                .orElse(null);
        long coveredThrough = summary == null ? 0L : summary.coveredThroughSeq();
        List<ContextItem> candidates = new ArrayList<>();
        if (summary != null) {
            candidates.add(summaryItem(summary));
        }
        List<ConversationMessage> recentMessages = recentMessages(conversationId,
                coveredThrough);
        for (ConversationMessage message : recentMessages) {
            ContextItem item = recentItem(message);
            if (item != null) {
                candidates.add(item);
            }
        }
        RecallOutcome recall = recall(conversation, question);
        candidates.addAll(recall.items());
        String summaryVersion = summaryVersion(summary);
        boolean degraded = recall.failed();
        ContextBundle bundle = assembler.assemble(candidates, summaryVersion, degraded,
                degraded ? DEGRADED_RECALL_FAILED : null);
        return new LoadedContext(bundle, recall.attempted(), recall.failed(),
                recall.items().size());
    }

    private List<ConversationMessage> recentMessages(String conversationId, long coveredThrough) {
        if (properties.recentWindowMessages() <= 0) {
            return List.of();
        }
        return store.listRecentMessages(conversationId, coveredThrough,
                properties.recentWindowMessages());
    }

    private ContextItem summaryItem(ConversationSummary summary) {
        String text = ContextSanitizer.sanitizeMessage(summary.summary());
        return new ContextItem("summary:" + summary.conversationId(), ContextSource.SUMMARY,
                summary.coveredThroughSeq(), "SUMMARY", text, estimator.estimate(text),
                ContextAssembler.PRIORITY_SUMMARY, "local", summary.updatedAt());
    }

    private ContextItem recentItem(ConversationMessage message) {
        String content = ContextSanitizer.sanitizeMessage(message.content());
        if (content.isBlank()) {
            return null;
        }
        return new ContextItem(message.messageId(), ContextSource.RECENT, message.seq(),
                message.role().name(), content, estimator.estimate(content),
                ContextAssembler.PRIORITY_RECENT, "local", message.createdAt());
    }

    private RecallOutcome recall(Conversation conversation, String question) {
        if (!properties.recallEnabled() || retriever == null || question == null
                || question.isBlank() || properties.recallTopK() <= 0
                || properties.recallMaxTokens() <= 0) {
            return new RecallOutcome(false, false, List.of());
        }
        try {
            List<ContextItem> recalled = retriever.recall(new RecallRequest(
                    conversation.conversationId(), conversation.userId(), question,
                    properties.recallTopK(), properties.recallMaxTokens()));
            if (recalled == null) {
                return new RecallOutcome(true, false, List.of());
            }
            List<ContextItem> normalized = new ArrayList<>(recalled.size());
            for (ContextItem item : recalled) {
                if (item != null) {
                    normalized.add(normalizeRecalled(item));
                }
            }
            return new RecallOutcome(true, false, List.copyOf(normalized));
        } catch (RuntimeException failure) {
            return new RecallOutcome(true, true, List.of());
        }
    }

    private static ContextItem normalizeRecalled(ContextItem item) {
        if (item.source() == ContextSource.RECALLED) {
            return item;
        }
        return new ContextItem(item.id(), ContextSource.RECALLED, item.seq(), item.role(),
                item.text(), item.tokenEstimate(), item.priority(), item.provider(),
                item.createdAt());
    }

    private static String summaryVersion(ConversationSummary summary) {
        if (summary == null) {
            return null;
        }
        String model = summary.modelVersion() == null ? "" : "@" + summary.modelVersion();
        return summary.strategy() + model + ":" + summary.coveredThroughSeq() + ":"
                + ContextHashing.sha256Hex(summary.summary()).substring(0, 16);
    }

    /** True when the configured trigger thresholds require compaction for this conversation. */
    public boolean shouldCompact(Conversation conversation) {
        Objects.requireNonNull(conversation, "conversation");
        if (!properties.enabled() || compressor == null) {
            return false;
        }
        String conversationId = conversation.conversationId();
        ConversationSummary existing = store.getSummary(conversationId).orElse(null);
        long coveredThrough = existing == null ? 0L : existing.coveredThroughSeq();
        List<ConversationMessage> messages = store.listMessages(conversationId, coveredThrough,
                COMPRESSION_SCAN_LIMIT);
        return !messages.isEmpty() && triggered(messages);
    }

    private CompressRequest buildCompressRequest(String conversationId,
                                                 List<ConversationMessage> messages,
                                                 ConversationSummary existing, Instant now) {
        return new CompressRequest(conversationId, messages, existing,
                properties.recentWindowMessages(), properties.recentWindowTokens(),
                properties.summaryMaxTokens(), now);
    }

    public CompactionResult compact(Conversation conversation, Instant now) {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(now, "now");
        if (!properties.enabled() || compressor == null) {
            return CompactionResult.notTriggered();
        }
        String conversationId = conversation.conversationId();
        ConversationSummary existing = store.getSummary(conversationId).orElse(null);
        long coveredThrough = existing == null ? 0L : existing.coveredThroughSeq();
        List<ConversationMessage> messages = store.listMessages(conversationId, coveredThrough,
                COMPRESSION_SCAN_LIMIT);
        if (messages.isEmpty() || !triggered(messages)) {
            return CompactionResult.notTriggered();
        }
        CompressRequest request = buildCompressRequest(conversationId, messages, existing, now);
        CompressedContext compressed;
        boolean failed = false;
        try {
            compressed = compressor.compress(request);
            if (compressed == null) {
                throw new IllegalStateException("Compressor returned no result");
            }
        } catch (RuntimeException failure) {
            failed = true;
            compressed = slidingWindow.compress(request);
        }
        compressed = boundKeptMessages(compressed);
        if (compressed.degraded()) {
            failed = true;
        }
        boolean saved = false;
        if (compressed.summary() != null) {
            try {
                store.saveSummary(compressed.summary());
                saved = true;
            } catch (RuntimeException failure) {
                failed = true;
            }
        }
        return new CompactionResult(true, true, failed, saved, compressed.summary());
    }

    private CompressedContext boundKeptMessages(CompressedContext compressed) {
        List<ConversationMessage> kept = compressed.keptMessages();
        int tokenBudget = Math.min(properties.recentWindowTokens(), properties.totalMaxTokens());
        CompressionWindows.Split bounded = CompressionWindows.split(kept, estimator,
                properties.recentWindowMessages(), tokenBudget);
        if (bounded.kept().size() == kept.size()) {
            return compressed;
        }
        return new CompressedContext(bounded.kept(), compressed.summary(), compressed.degraded(),
                compressed.degradedReason(), compressed.strategy());
    }

    private boolean triggered(List<ConversationMessage> messages) {
        if (messages.size() > properties.recentWindowMessages()) {
            return true;
        }
        int tokens = 0;
        for (ConversationMessage message : messages) {
            tokens += estimator.estimate(message.content());
        }
        return tokens > properties.summaryTriggerTokens();
    }

    private record RecallOutcome(boolean attempted, boolean failed, List<ContextItem> items) {
    }
}
