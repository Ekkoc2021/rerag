package com.rerag.service.context;

import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.ConversationSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Hybrid context provider: the local store is authoritative. Every turn is always written
 * locally (and mirrored to the external service best-effort); loading merges local context with
 * external items, leaving deduplication, priority and token budgeting to {@link ContextAssembler}
 * so external items are always the lowest priority. Any external failure degrades to local
 * context with {@code degraded=true} and reason {@value #DEGRADED_PROVIDER_UNAVAILABLE} without
 * failing the answer.
 */
public final class HybridContextProvider implements ContextProvider {

    public static final String DEGRADED_PROVIDER_UNAVAILABLE = "external_provider_unavailable";
    public static final String METRIC_PROVIDER = "external-provider";

    private final LocalContextProvider local;
    private final ExternalContextProvider external;
    private final ContextAssembler assembler;
    private final ContextMetrics metrics;

    public HybridContextProvider(LocalContextProvider local, ExternalContextProvider external,
                                 ContextAssembler assembler, ContextMetrics metrics) {
        this.local = Objects.requireNonNull(local, "local");
        this.external = Objects.requireNonNull(external, "external");
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.metrics = metrics == null ? ContextMetrics.noop() : metrics;
    }

    @Override
    public ContextProviderResult load(LoadContextRequest request) {
        Objects.requireNonNull(request, "request");
        ContextProviderResult localResult = local.load(request);
        try {
            ContextBundle externalBundle = external.loadExternal(request);
            if (externalBundle.items().isEmpty()) {
                return localResult;
            }
            List<ContextItem> merged = new ArrayList<>(localResult.bundle().items());
            merged.addAll(externalBundle.items());
            ContextBundle localBundle = localResult.bundle();
            ContextBundle assembled = assembler.assemble(merged, localBundle.summaryVersion(),
                    localBundle.degraded(), localBundle.degradedReason());
            return new ContextProviderResult(assembled, localResult.recallAttempted(),
                    localResult.recallFailed(), localResult.recalledCount());
        } catch (RuntimeException failure) {
            metrics.providerFailure(METRIC_PROVIDER);
            return degradeToLocal(localResult);
        }
    }

    /**
     * External failure is the primary degradation reason; an earlier local recall failure is
     * still reported through {@code recallFailed} and its own metric.
     */
    private ContextProviderResult degradeToLocal(ContextProviderResult localResult) {
        ContextBundle localBundle = localResult.bundle();
        ContextBundle degraded = assembler.assemble(localBundle.items(),
                localBundle.summaryVersion(), true, DEGRADED_PROVIDER_UNAVAILABLE);
        return new ContextProviderResult(degraded, localResult.recallAttempted(),
                localResult.recallFailed(), localResult.recalledCount());
    }

    @Override
    public AppendTurnResult appendTurn(TurnRecord record) {
        Objects.requireNonNull(record, "record");
        AppendTurnResult localResult = local.appendTurn(record);
        external.appendExternal(localResult, record.userId());
        return localResult;
    }

    @Override
    public Optional<ConversationSummary> compact(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        return local.compact(request);
    }

    @Override
    public ContextCompactionOutcome compactWithOutcome(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        return local.compactWithOutcome(request);
    }

    @Override
    public String toString() {
        return "HybridContextProvider[local=LocalContextProvider, external=" + external + ']';
    }
}
