package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;

/**
 * Generates an answer draft from the caller question and the evidence that passed reflection.
 * Implementations must cite only the supplied evidence, must not widen or invent sources and must
 * keep the draft within {@link #MAX_ANSWER_LENGTH} code points. A malformed or contract-breaking
 * output is reported as {@link LlmResponseException}; an invocation/transport failure is reported
 * as {@link ModelInvocationException}.
 */
public interface AnswerGenerator {

    /** Maximum accepted answer draft length in Unicode code points. */
    int MAX_ANSWER_LENGTH = 8_000;

    AnswerDraft generate(String question, List<EvidenceHit> evidence);

    default AnswerDraft generate(String question, List<EvidenceHit> evidence, RequestScope scope) {
        return generate(question, evidence);
    }
}
