package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.Objects;

/**
 * What the generator produced from one set of eligible evidence: either an answer draft with the
 * evidence it claims to cite, or an explicit refusal because the evidence cannot support an answer.
 * The draft is not a final answer: deterministic verification still checks every citation and every
 * numeric token before the graph may expose it.
 */
public sealed interface AnswerDraft {

    /** A candidate answer. The text must carry at least one {@code [eN]} citation marker. */
    record Answered(String text, List<EvidenceHit> citedEvidence) implements AnswerDraft {
        public Answered {
            Objects.requireNonNull(text, "text");
            citedEvidence = List.copyOf(Objects.requireNonNull(citedEvidence, "citedEvidence"));
        }
    }

    /** The model judged that the supplied evidence cannot answer the question. */
    record Refused(String reason) implements AnswerDraft {
        public Refused {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
