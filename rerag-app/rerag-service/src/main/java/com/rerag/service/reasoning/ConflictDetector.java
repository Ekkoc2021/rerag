package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Deterministic conflict detection. Two applicable official hits with the same full dimensions map
 * whose validity windows overlap but whose text differs are a conflict: the answer must refuse
 * instead of picking a winner. Comparing the full dimensions map works for any generic schema; a
 * configurable conflict key is a follow-up policy item. Experience notes never conflict with official evidence,
 * so an official answer stands even when a different experience note is retrieved alongside it.
 */
final class ConflictDetector {

    private ConflictDetector() {
    }

    static Optional<List<EvidenceHit>> findConflict(List<EvidenceHit> evidence, RequestScope scope) {
        List<EvidenceHit> official = evidence.stream()
                .filter(hit -> hit.trust() == TrustLevel.OFFICIAL)
                .filter(hit -> EvidenceApplicability.appliesToScope(hit, scope))
                .toList();
        for (int left = 0; left < official.size(); left++) {
            for (int right = left + 1; right < official.size(); right++) {
                EvidenceHit first = official.get(left);
                EvidenceHit second = official.get(right);
                // A handbook or catalog covers many facts. Text inequality alone cannot
                // prove a conflict there. The assessor's explicit conflicts still apply.
                if (!multiTopic(first, scope) && !multiTopic(second, scope)
                        && isConflictPair(first, second) && !separateCourseSections(first, second, scope)) {
                    return Optional.of(List.of(first, second));
                }
            }
        }
        return Optional.empty();
    }

    // Only the implicit text-inequality heuristic is narrowed. A declared assessor conflict
    // is still checked by ReflectNode, including contradictory statements in different sections.
    private static boolean separateCourseSections(EvidenceHit a, EvidenceHit b, RequestScope scope) {
        if (!scope.courseOnly() || !a.dimensions().isEmpty() || a.documentVersion() != b.documentVersion()) {
            return false;
        }
        int colon = a.chunkId().indexOf(':');
        if (colon <= 0 || !b.chunkId().startsWith(a.chunkId().substring(0, colon + 1))) return false;
        String left = heading(a.sourceAnchor());
        String right = heading(b.sourceAnchor());
        int split = left.lastIndexOf('/');
        return split > 0 && split == right.lastIndexOf('/') && !left.equals(right)
                && left.substring(0, split).equals(right.substring(0, split));
    }

    private static String heading(String anchor) {
        int hash = anchor.lastIndexOf("#L");
        if (hash < 1 || !anchor.substring(hash).matches("#L[0-9]+(?:-L?[0-9]+)?")) return "";
        return anchor.substring(0, hash).strip();
    }

    private static boolean multiTopic(EvidenceHit hit, RequestScope scope) {
        int colon = hit.chunkId().indexOf(':');
        return colon > 0 && scope.multiTopicVersions().contains(
                hit.chunkId().substring(0, colon) + "@" + hit.documentVersion());
    }

    /**
     * Whether two hits describe a genuine contradiction. Both hits must have equal authority, come
     * from different chunks (a version upgrade of the same chunk is not a contradiction), share the
     * same full dimensions map, overlap in validity, and disagree in text.
     */
    static boolean isConflictPair(EvidenceHit first, EvidenceHit second) {
        return first.trust() == second.trust()
                && !first.chunkId().equals(second.chunkId())
                && sameApplicability(first, second)
                && windowsOverlap(first, second)
                && !first.text().equals(second.text());
    }

    static boolean sameApplicability(EvidenceHit first, EvidenceHit second) {
        return first.dimensions().equals(second.dimensions());
    }

    static boolean windowsOverlap(EvidenceHit first, EvidenceHit second) {
        Instant firstStart = first.validFrom() == null ? Instant.MIN : first.validFrom();
        Instant firstEnd = first.validUntil() == null ? Instant.MAX : first.validUntil();
        Instant secondStart = second.validFrom() == null ? Instant.MIN : second.validFrom();
        Instant secondEnd = second.validUntil() == null ? Instant.MAX : second.validUntil();
        return firstStart.isBefore(secondEnd) && secondStart.isBefore(firstEnd);
    }
}
