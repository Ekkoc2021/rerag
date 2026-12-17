package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic applicability rules. Every dimension in the server-resolved scope must be present
 * and equal on the hit; an empty scope dimension map matches any evidence dimensions. A validity
 * window is half-open and a null bound means unbounded.
 */
final class EvidenceApplicability {

    private EvidenceApplicability() {
    }

    static boolean appliesToScope(EvidenceHit hit, RequestScope scope) {
        for (Map.Entry<String, String> dimension : scope.dimensions().entrySet()) {
            if (!Objects.equals(hit.dimensions().get(dimension.getKey()),
                    dimension.getValue())) {
                return false;
            }
        }
        return isEffectiveAt(hit, scope.asOf());
    }

    static boolean isEffectiveAt(EvidenceHit hit, Instant asOf) {
        return (hit.validFrom() == null || !asOf.isBefore(hit.validFrom()))
                && (hit.validUntil() == null || asOf.isBefore(hit.validUntil()));
    }
}
