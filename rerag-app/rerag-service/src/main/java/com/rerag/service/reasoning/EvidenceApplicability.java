package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.time.Instant;

/**
 * Deterministic applicability rules. The scope is resolved by the server, so evidence for another
 * region or channel can never satisfy the question; product is enforced only when the server scope
 * names one. A validity window is half-open and a null bound means unbounded.
 */
final class EvidenceApplicability {

    private EvidenceApplicability() {
    }

    /**
     * Region and channel use the same exact-match rule: evidence from another region is rejected
     * just like evidence from another channel. Product is enforced only when the scope names one,
     * because a free-text question may legitimately retrieve several products.
     */
    static boolean appliesToScope(EvidenceHit hit, RequestScope scope) {
        return hit.region().equals(scope.region())
                && hit.channel().equals(scope.channel())
                && (scope.productCode() == null || hit.productCode().equals(scope.productCode()))
                && isEffectiveAt(hit, scope.asOf());
    }

    static boolean isEffectiveAt(EvidenceHit hit, Instant asOf) {
        return (hit.validFrom() == null || !asOf.isBefore(hit.validFrom()))
                && (hit.validUntil() == null || asOf.isBefore(hit.validUntil()));
    }
}
