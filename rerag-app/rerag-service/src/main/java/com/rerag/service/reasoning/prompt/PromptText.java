package com.rerag.service.reasoning.prompt;

/**
 * Hardening for prompt data blocks. User questions, sub-question text and evidence text are
 * untrusted: they can contain the block delimiters or be extremely long. Every untrusted value
 * goes through {@link #data(String, int)}, which breaks any run of three or more {@code <} or
 * {@code >} characters with invisible zero-width spaces and truncates on code-point boundaries. A
 * truncated value gets a marker suffix, so the returned string may be a few code points longer than
 * the requested limit.
 */
public final class PromptText {

    public static final int MAX_QUESTION_LENGTH = 4_000;
    public static final int MAX_SUB_QUESTION_LENGTH = 2_000;
    public static final int MAX_EVIDENCE_TEXT_LENGTH = 8_000;

    private static final char ZERO_WIDTH_SPACE = '​';
    private static final String TRUNCATION_MARKER = "…[截断]";

    private PromptText() {
    }

    /** Escapes delimiter sequences and truncates a data value to at most {@code maxCodePoints}. */
    public static String data(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        String escaped = escapeDelimiterRuns(value);
        if (escaped.codePointCount(0, escaped.length()) <= maxCodePoints) {
            return escaped;
        }
        int end = escaped.offsetByCodePoints(0, maxCodePoints);
        return escaped.substring(0, end) + TRUNCATION_MARKER;
    }

    /**
     * Escapes delimiter sequences and bounds the result to {@code maxCodePoints} in total. Unlike
     * {@link #data(String, int)}, the truncation marker is counted inside the limit, so a caller
     * that needs a hard storage or prompt bound never gets a value longer than requested.
     */
    public static String dataWithin(String value, int maxCodePoints) {
        if (value == null || maxCodePoints <= 0) {
            return "";
        }
        String escaped = escapeDelimiterRuns(value);
        if (escaped.codePointCount(0, escaped.length()) <= maxCodePoints) {
            return escaped;
        }
        int markerLength = TRUNCATION_MARKER.codePointCount(0, TRUNCATION_MARKER.length());
        if (maxCodePoints <= markerLength) {
            int end = escaped.offsetByCodePoints(0, maxCodePoints);
            return escaped.substring(0, end);
        }
        int end = escaped.offsetByCodePoints(0, maxCodePoints - markerLength);
        return escaped.substring(0, end) + TRUNCATION_MARKER;
    }

    /**
     * Breaks every run of at least three identical angle brackets in one linear pass. Single and
     * double brackets are left untouched; a long run such as {@code >>>>>} becomes
     * {@code >​>​>​>​>}, so no literal {@code <<<} or {@code >>>} can remain
     * regardless of run length or replacement order.
     */
    private static String escapeDelimiterRuns(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            int runEnd = index + 1;
            while (runEnd < value.length() && value.charAt(runEnd) == current) {
                runEnd++;
            }
            int runLength = runEnd - index;
            escaped.append(current);
            for (int offset = 1; offset < runLength; offset++) {
                if (runLength >= 3 && (current == '<' || current == '>')) {
                    escaped.append(ZERO_WIDTH_SPACE);
                }
                escaped.append(current);
            }
            index = runEnd;
        }
        return escaped.toString();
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
