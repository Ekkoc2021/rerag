package com.rerag.service.context;

import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.ConversationSummary;
import java.util.Optional;

/**
 * Context management facade used by the answer path. It loads bounded context for a turn,
 * persists/mirrors completed turns and optionally compacts long conversations. The local
 * conversation store always remains the authoritative source of ownership, messages and
 * summaries; third-party implementations only contribute context or compression. External context
 * items are never answer evidence.
 */
public interface ContextProvider {

    ContextProviderResult load(LoadContextRequest request);

    AppendTurnResult appendTurn(TurnRecord record);

    Optional<ConversationSummary> compact(CompactRequest request);

    /**
     * Same compaction call with trigger/failure facts for metrics. Implementations that do not
     * report details derive them from the returned summary.
     */
    default ContextCompactionOutcome compactWithOutcome(CompactRequest request) {
        Optional<ConversationSummary> summary = compact(request);
        return summary.map(value -> new ContextCompactionOutcome(true, true, false, true, value))
                .orElseGet(ContextCompactionOutcome::notTriggered);
    }
}
