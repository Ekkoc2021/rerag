package com.rerag.service.context;

import com.rerag.service.observ.PiiRedactor;

/**
 * Shared PII redaction, control-character stripping and code-point/token bounding for stored and
 * rendered context text. The length limits are fixed safe defaults (they are not external
 * configuration) so every adapter and third-party context source is bounded consistently.
 */
public final class ContextSanitizer {

    public static final int MAX_STORED_MESSAGE_CODE_POINTS = 4_000;
    public static final int MAX_RENDERED_ITEM_CODE_POINTS = 4_000;
    public static final int MAX_REWRITTEN_QUESTION_CODE_POINTS = 2_000;

    private ContextSanitizer() {
    }

    /** Redacts PII, strips unsafe control characters and bounds stored message content. */
    public static String sanitizeMessage(String value) {
        if (value == null) {
            return "";
        }
        return truncateCodePoints(stripControlCharacters(PiiRedactor.redact(value)),
                MAX_STORED_MESSAGE_CODE_POINTS);
    }

    /** True when the text contains any Unicode control character (including NUL). */
    public static boolean hasControlCharacter(String value) {
        if (value == null) {
            return false;
        }
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes NUL and unsafe control characters while keeping ordinary line breaks and tabs so
     * stored multi-line assistant answers stay readable.
     */
    public static String stripControlCharacters(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        StringBuilder cleaned = new StringBuilder(value.length());
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\r'
                    && codePoint != '\t') {
                continue;
            }
            cleaned.appendCodePoint(codePoint);
        }
        return cleaned.toString();
    }

    public static String redactAndTruncate(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        return truncateCodePoints(PiiRedactor.redact(value), maxCodePoints);
    }

    public static String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null || maxCodePoints <= 0) {
            return "";
        }
        int codePoints = value.codePointCount(0, value.length());
        if (codePoints <= maxCodePoints) {
            return value;
        }
        if (maxCodePoints == 1) {
            return value.substring(0, value.offsetByCodePoints(0, 1));
        }
        int end = value.offsetByCodePoints(0, maxCodePoints - 1);
        return value.substring(0, end) + "…";
    }

    /** Truncates text on code-point boundaries until its estimated token count fits. */
    public static String capTokens(String value, TokenEstimator estimator, int maxTokens) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (maxTokens <= 0) {
            return "";
        }
        if (estimator.estimate(value) <= maxTokens) {
            return value;
        }
        int codePoints = value.codePointCount(0, value.length());
        int low = 0;
        int high = codePoints;
        while (low < high) {
            int mid = (low + high + 1) / 2;
            int end = value.offsetByCodePoints(0, mid);
            if (estimator.estimate(value.substring(0, end)) <= maxTokens) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        if (low == 0) {
            return "";
        }
        return value.substring(0, value.offsetByCodePoints(0, low));
    }
}
