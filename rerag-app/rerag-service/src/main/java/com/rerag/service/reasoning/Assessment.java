package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.List;
import java.util.Objects;

/**
 * The assessor's conclusion for one sub-question. A gap carries the criteria to retry with.
 * Supporting evidence for a sufficient verdict must come from the evidence retrieved for that
 * sub-question; an empty or invented citation invalidates the verdict so the run fails closed.
 * Conflicting evidence may be any evidence supplied to the assessor.
 */
public sealed interface Assessment {

    /**
     * The sub-question is covered by the named evidence. Every citation must be present in the
     * evidence retrieved for this sub-question; otherwise the verdict is treated as unanswerable.
     */
    record Sufficient(List<EvidenceHit> supportingEvidence) implements Assessment {
        public Sufficient {
            supportingEvidence = List.copyOf(Objects.requireNonNull(supportingEvidence, "supportingEvidence"));
        }
    }

    /** More evidence is needed; retry with these criteria while the round budget allows. */
    record Gap(EvidenceQuery.Request newCriteria) implements Assessment {
        public Gap {
            Objects.requireNonNull(newCriteria, "newCriteria");
        }
    }

    /** The knowledge base cannot answer the sub-question. */
    record Unanswerable(String reason) implements Assessment {
        public Unanswerable {
            if (Objects.requireNonNull(reason, "reason").isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }

    /** Equally applicable evidence disagrees; no side may be chosen automatically. */
    record Conflict(List<EvidenceHit> conflictingEvidence) implements Assessment {
        public Conflict {
            conflictingEvidence = List.copyOf(Objects.requireNonNull(conflictingEvidence, "conflictingEvidence"));
        }
    }
}
