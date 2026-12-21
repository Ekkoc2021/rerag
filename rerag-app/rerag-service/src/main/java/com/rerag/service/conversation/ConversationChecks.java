package com.rerag.service.conversation;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** Shared validation and timestamp normalization for conversation value objects. */
final class ConversationChecks {

    static final int MAX_ID_CODE_POINTS = 256;
    static final int MAX_TITLE_CODE_POINTS = 200;

    private ConversationChecks() {
    }

    static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        rejectNul(value, name);
        return value;
    }

    static String requireTextWithin(String value, String name, int maxCodePoints) {
        String text = requireText(value, name);
        if (text.codePointCount(0, text.length()) > maxCodePoints) {
            throw new IllegalArgumentException(name + " must be at most " + maxCodePoints
                    + " characters");
        }
        return text;
    }

    static String optionalText(String value, String name) {
        if (value == null) {
            return null;
        }
        rejectNul(value, name);
        return value;
    }

    static String nullableTitle(String value) {
        if (value == null) {
            return null;
        }
        rejectNul(value, "title");
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_TITLE_CODE_POINTS) {
            int end = trimmed.offsetByCodePoints(0, MAX_TITLE_CODE_POINTS);
            return trimmed.substring(0, end);
        }
        return trimmed;
    }

    static void rejectNul(String value, String name) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
    }

    static Instant requireInstant(Instant value, String name) {
        return Objects.requireNonNull(value, name);
    }

    static Instant truncateToMicros(Instant value) {
        return value == null ? null : value.truncatedTo(ChronoUnit.MICROS);
    }

    static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
