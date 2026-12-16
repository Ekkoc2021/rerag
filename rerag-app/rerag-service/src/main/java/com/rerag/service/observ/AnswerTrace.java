package com.rerag.service.observ;

import com.rerag.service.reasoning.prompt.PromptText;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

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
 * {@code knowledgeSpaces} are sorted so the same granted set always serializes identically.
 *
 * <p>This is a diagnostic snapshot, not an audit record: the in-memory adapter is bounded by count,
 * and a durable store may have a different retention policy.
 */
public record AnswerTrace(
        String traceId,
        String userId,
        List<String> knowledgeSpaces,
        String question,
        String productCode,
        String region,
        String channel,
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

    private static final String EMAIL_MASK = "[邮箱]";
    private static final String ID_CARD_MASK = "[证件号]";
    private static final String MOBILE_MASK = "[手机号]";

    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
                    + "(?![A-Za-z0-9.-])");
    private static final Pattern ID_CARD_18 = Pattern.compile(
            "(?<![0-9A-Za-z])[1-9]\\d{5}(?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])"
                    + "(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?![0-9A-Za-z])");
    private static final Pattern ID_CARD_15 = Pattern.compile(
            "(?<![0-9A-Za-z])[1-9]\\d{5}\\d{2}(?:0[1-9]|1[0-2])"
                    + "(?:0[1-9]|[12]\\d|3[01])\\d{3}(?![0-9A-Za-z])");
    private static final Pattern MOBILE = Pattern.compile(
            "(?<![0-9])1[3-9]\\d{9}(?![0-9])");

    public AnswerTrace {
        traceId = requireText(traceId, "traceId");
        userId = requireText(userId, "userId");
        question = PromptText.dataWithin(
                redact(Objects.requireNonNull(question, "question")),
                MAX_QUESTION_CODE_POINTS);
        if (question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        knowledgeSpaces = Objects.requireNonNull(knowledgeSpaces, "knowledgeSpaces").stream()
                .map(space -> requireText(space, "knowledgeSpace"))
                .distinct()
                .sorted()
                .toList();
        productCode = optionalText(productCode, "productCode");
        region = requireText(region, "region");
        channel = requireText(channel, "channel");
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

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    /**
     * Masks the PII forms that can appear in a free-text question. E-mail is masked first so a
     * phone-like local part cannot be redacted separately and leave a broken address marker; ID
     * cards are tried before mobiles so an 18-digit value is never partially matched as a mobile.
     */
    private static String redact(String value) {
        String redacted = EMAIL.matcher(value).replaceAll(EMAIL_MASK);
        redacted = ID_CARD_18.matcher(redacted).replaceAll(ID_CARD_MASK);
        redacted = ID_CARD_15.matcher(redacted).replaceAll(ID_CARD_MASK);
        return MOBILE.matcher(redacted).replaceAll(MOBILE_MASK);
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
