package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;

/**
 * Decides whether the retrieved evidence supports one sub-question. This is the semantic
 * judgement boundary: deterministic scope, channel and validity filtering already happened in the
 * retriever and must not be relaxed here.
 */
public interface EvidenceAssessor {

    Assessment assess(SubQuestion subQuestion, List<EvidenceHit> evidence);
}
