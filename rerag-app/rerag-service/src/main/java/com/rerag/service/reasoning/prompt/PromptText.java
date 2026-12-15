package com.rerag.service.reasoning.prompt;

/**
 * Hardening for prompt data blocks. User questions, sub-question text and evidence text are
 * untrusted: they can contain the block delimiters or be extremely long. Every untrusted value
 * goes through {@link #data(String, int)}, which breaks literal {@code <<<}/{@code >>>} sequences
 * with invisible zero-width spaces and truncates on code-point boundaries. A truncated value gets a
 * marker suffix, so the returned string may be a few code points longer than the requested limit.
 */
public final class PromptText {

    public static final int MAX_QUESTION_LENGTH = 4_000;
    public static final int MAX_SUB_QUESTION_LENGTH = 2_000;
    public static final int MAX_EVIDENCE_TEXT_LENGTH = 8_000;

    private static final String LEFT_DELIMITER = "<<<";
    private static final String RIGHT_DELIMITER = ">>>";
    private static final String SAFE_LEFT_DELIMITER = "<​<​<";
    private static final String SAFE_RIGHT_DELIMITER = ">​>​>";
    private static final String TRUNCATION_MARKER = "…[截断]";

    private PromptText() {
    }

    /** Escapes delimiter sequences and truncates a data value to at most {@code maxCodePoints}. */
    public static String data(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace(LEFT_DELIMITER, SAFE_LEFT_DELIMITER)
                .replace(RIGHT_DELIMITER, SAFE_RIGHT_DELIMITER);
        if (escaped.codePointCount(0, escaped.length()) <= maxCodePoints) {
            return escaped;
        }
        int end = escaped.offsetByCodePoints(0, maxCodePoints);
        return escaped.substring(0, end) + TRUNCATION_MARKER;
    }

    /**
     * The exact evidence-body view shown to the answer generator. Verification must use this same
     * view, otherwise a number that only exists in the truncated tail could appear to be grounded
     * in evidence the model never saw.
     */
    public static String evidenceText(String value) {
        return data(value, MAX_EVIDENCE_TEXT_LENGTH);
    }
}
