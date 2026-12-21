package com.rerag.service.observ;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable per-answer trace: what was asked, in which server-resolved scope, and how the answer
 * path ended. It stores only correlation data and the already public outcome - never the answer
 * text, evidence body, credentials or other secrets.
 *
 * <p>The question and optional rewritten question are redacted, truncated and hardened before
 * storage: PII is masked before truncation and delimiter runs are broken by
 * {@link PromptText#dataWithin}. Multi-turn metadata ({@code conversationId}, {@code messageId},
 * {@code turnSeq}, {@code rewrittenQuestion} and context fields) is optional and null for
 * single-turn requests. Context metadata never carries raw context text, only counts, strategy
 * and version identifiers.
 */
public record AnswerTrace(
        String traceId,
        String userId,
        List<String> knowledgeSpaces,
        String question,
        Map<String, String> dimensions,
        Instant asOf,
        String outcome,
        String refusalReason,
        boolean degraded,
        int rounds,
        boolean cached,
        int citationCount,
        long durationMillis,
        Instant createdAt,
        String conversationId,
        String messageId,
        Long turnSeq,
        String rewrittenQuestion,
        String contextStrategy,
        String summaryVersion,
        Integer contextItemCount,
        Integer contextTokens,
        Boolean contextDegraded,
        Boolean rewriteDegraded,
        List<Long> recalledSeqs) {

    /** Maximum stored question length, on code-point boundaries. */
    public static final int MAX_QUESTION_CODE_POINTS = 500;
    /** Maximum number of recalled message sequence numbers retained on one trace. */
    public static final int MAX_RECALLED_SEQS = 64;
    private static final int MAX_ID_CODE_POINTS = 256;
    private static final int MAX_CONTEXT_LABEL_CODE_POINTS = 256;

    /** Compatibility constructor for single-turn traces without conversation metadata. */
    public AnswerTrace(String traceId, String userId, List<String> knowledgeSpaces,
                       String question, Map<String, String> dimensions, Instant asOf,
                       String outcome, String refusalReason, boolean degraded, int rounds,
                       boolean cached, int citationCount, long durationMillis,
                       Instant createdAt) {
        this(traceId, userId, knowledgeSpaces, question, dimensions, asOf, outcome,
                refusalReason, degraded, rounds, cached, citationCount, durationMillis,
                createdAt, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** Backwards-compatible constructor before recalledSeqs was added. */
    public AnswerTrace(String traceId, String userId, List<String> knowledgeSpaces,
                       String question, Map<String, String> dimensions, Instant asOf,
                       String outcome, String refusalReason, boolean degraded, int rounds,
                       boolean cached, int citationCount, long durationMillis,
                       Instant createdAt, String conversationId, String messageId, Long turnSeq,
                       String rewrittenQuestion, String contextStrategy, String summaryVersion,
                       Integer contextItemCount, Integer contextTokens, Boolean contextDegraded,
                       Boolean rewriteDegraded) {
        this(traceId, userId, knowledgeSpaces, question, dimensions, asOf, outcome,
                refusalReason, degraded, rounds, cached, citationCount, durationMillis,
                createdAt, conversationId, messageId, turnSeq, rewrittenQuestion,
                contextStrategy, summaryVersion, contextItemCount, contextTokens,
                contextDegraded, rewriteDegraded, null);
    }

    public AnswerTrace {
        traceId = requireText(traceId, "traceId");
        userId = requireText(userId, "userId");
        question = sanitizedQuestion(Objects.requireNonNull(question, "question"));
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        knowledgeSpaces = Objects.requireNonNull(knowledgeSpaces, "knowledgeSpaces").stream()
                .map(space -> requireText(space, "knowledgeSpace"))
                .distinct()
                .sorted()
                .toList();
        dimensions = Dimensions.of(dimensions);
        Objects.requireNonNull(asOf, "asOf");
        outcome = requireText(outcome, "outcome");
        refusalReason = optionalText(refusalReason, "refusalReason");
        requireNonNegative(rounds, "rounds");
        requireNonNegative(citationCount, "citationCount");
        if (durationMillis < 0) {
            throw new IllegalArgumentException("durationMillis must not be negative");
        }
        Objects.requireNonNull(createdAt, "createdAt");
        conversationId = optionalId(conversationId, "conversationId");
        messageId = optionalId(messageId, "messageId");
        if (turnSeq != null) {
            requireNonNegative(turnSeq, "turnSeq");
        }
        rewrittenQuestion = sanitizedQuestion(rewrittenQuestion);
        contextStrategy = optionalLabel(contextStrategy, "contextStrategy");
        summaryVersion = optionalLabel(summaryVersion, "summaryVersion");
        if (contextItemCount != null) {
            requireNonNegative(contextItemCount, "contextItemCount");
        }
        if (contextTokens != null) {
            requireNonNegative(contextTokens, "contextTokens");
        }
        if (recalledSeqs != null) {
            java.util.ArrayList<Long> bounded = new java.util.ArrayList<>();
            for (Long seq : recalledSeqs) {
                if (seq == null) {
                    throw new IllegalArgumentException("recalledSeqs must not contain null");
                }
                requireNonNegative(seq, "recalledSeqs");
                if (bounded.size() < MAX_RECALLED_SEQS) {
                    bounded.add(seq);
                }
            }
            recalledSeqs = List.copyOf(bounded);
        }
    }

    private static String sanitizedQuestion(String value) {
        if (value == null) {
            return null;
        }
        String sanitized = PromptText.dataWithin(PiiRedactor.redact(value),
                MAX_QUESTION_CODE_POINTS);
        return sanitized.isBlank() ? null : sanitized;
    }

    private static String optionalId(String value, String name) {
        if (value == null) {
            return null;
        }
        rejectNul(value, name);
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_ID_CODE_POINTS) {
            throw new IllegalArgumentException(name + " must be at most " + MAX_ID_CODE_POINTS
                    + " characters");
        }
        return trimmed;
    }

    private static String optionalLabel(String value, String name) {
        if (value == null) {
            return null;
        }
        rejectNul(value, name);
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        return PromptText.dataWithin(trimmed, MAX_CONTEXT_LABEL_CODE_POINTS);
    }

    private static void rejectNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
    }

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        rejectNul(value, name);
        return value;
    }

    private static String optionalText(String value, String name) {
        if (value == null) {
            return null;
        }
        return requireText(value, name);
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
