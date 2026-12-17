package com.rerag.service.observ;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable per-answer trace: what was asked, in which server-resolved scope, and how the answer
 * path ended. It stores only correlation data and the already public outcome - never the answer
 * text, evidence body, credentials or other secrets.
 *
 * <p>{@code userId} is kept exactly as the resolved identity supplied it. The question is redacted,
 * truncated and hardened before it is stored: mainland mobile numbers, 15/18 digit ID cards and
 * e-mail addresses are replaced by fixed markers, delimiter runs are broken by
 * {@link PromptText#dataWithin}, and the stored value never exceeds
 * {@link #MAX_QUESTION_CODE_POINTS} code points. Redaction runs before truncation so a PII value
 * that crosses the boundary cannot leave a usable prefix. Fixed-length digit runs are matched only
 * on digit/letter boundaries, so a longer ordinary number is not partially redacted.
 * {@code knowledgeSpaces} are sorted and {@code dimensions} are normalized into a sorted immutable
 * map so the same grant set and scope serialize identically.
 *
 * <p>This is a diagnostic snapshot, not an audit record: the in-memory adapter is bounded by count,
 * and a durable store may have a different retention policy.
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
        Instant createdAt) {

    /** Maximum stored question length, on code-point boundaries. */
    public static final int MAX_QUESTION_CODE_POINTS = 500;

    public AnswerTrace {
        traceId = requireText(traceId, "traceId");
        userId = requireText(userId, "userId");
        question = PromptText.dataWithin(
                PiiRedactor.redact(Objects.requireNonNull(question, "question")),
                MAX_QUESTION_CODE_POINTS);
        if (question.isBlank()) {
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
    }

    /** Backward-compatible constructor mapping legacy fields to dimension keys. */
    public AnswerTrace(String traceId, String userId, List<String> knowledgeSpaces, String question,
                       String productCode, String region, String channel, Instant asOf,
                       String outcome, String refusalReason, boolean degraded, int rounds,
                       boolean cached, int citationCount, long durationMillis, Instant createdAt) {
        this(traceId, userId, knowledgeSpaces, question,
                legacyDimensions(productCode, region, channel), asOf, outcome, refusalReason,
                degraded, rounds, cached, citationCount, durationMillis, createdAt);
    }

    private static Map<String, String> legacyDimensions(String productCode, String region,
                                                        String channel) {
        Map<String, String> dims = new LinkedHashMap<>();
        if (productCode != null) {
            dims.put(Dimensions.PRODUCT, productCode);
        }
        dims.put(Dimensions.REGION, requireText(region, "region"));
        dims.put(Dimensions.CHANNEL, requireText(channel, "channel"));
        return dims;
    }

    public String productCode() {
        return dimensions.get(Dimensions.PRODUCT);
    }

    public String region() {
        return dimensions.get(Dimensions.REGION);
    }

    public String channel() {
        return dimensions.get(Dimensions.CHANNEL);
    }

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private static String optionalText(String value, String name) {
        if (value == null) {
            return null;
        }
        return requireText(value, name);
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
