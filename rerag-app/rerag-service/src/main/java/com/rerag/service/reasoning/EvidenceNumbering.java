package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Assigns the opaque references {@code e1..eN} used by the model adapters and resolves them back
 * to canonical hits. Identical records are deduplicated, conflicting metadata for one identity
 * fails hard as an upstream data bug, and the order is stable on {@code chunkId@version} so the
 * generator and the deterministic verifier number the same evidence list identically.
 */
final class EvidenceNumbering {

    private EvidenceNumbering() {
    }

    static Map<String, EvidenceHit> number(List<EvidenceHit> evidence) {
        Map<String, EvidenceHit> unique = new LinkedHashMap<>();
        for (EvidenceHit hit : evidence) {
            Objects.requireNonNull(hit, "evidence hit");
            String key = key(hit);
            EvidenceHit previous = unique.putIfAbsent(key, hit);
            if (previous != null && !previous.equals(hit)) {
                // The retriever/index returned two different records for one identity. This is an
                // upstream data bug, not a model contract violation, so it must fail hard and must
                // not be degraded into a refusal.
                throw new IllegalArgumentException(
                        "Conflicting evidence metadata for the same evidence id: " + key);
            }
        }
        List<EvidenceHit> ordered = new ArrayList<>(unique.values());
        ordered.sort(Comparator.comparing(EvidenceNumbering::key));
        Map<String, EvidenceHit> byNumber = new LinkedHashMap<>();
        int number = 1;
        for (EvidenceHit hit : ordered) {
            byNumber.put("e" + number++, hit);
        }
        return byNumber;
    }

    /** Internal identity: the same chunk at a different version is a different piece of evidence. */
    static String key(EvidenceHit hit) {
        return hit.chunkId() + "@" + hit.documentVersion();
    }
}
