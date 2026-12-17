package com.rerag.service.ticket;

import java.time.Instant;
import java.util.Objects;

/**
 * One historical ticket read from a configured source. Question/description and resolution are the
 * only fields sent to QA extraction; optional scope and validity fields override source defaults
 * for that ticket. Both {@code updatedAt} and {@code createdAt} are optional; tie-breaking uses
 * {@code updatedAt} first and falls back to {@code createdAt}, then the epoch.
 */
public record RawTicket(
        String id,
        String questionOrDescription,
        String resolution,
        Instant updatedAt,
        Instant createdAt,
        String knowledgeSpace,
        String productCode,
        String region,
        String channel,
        Instant validFrom,
        Instant validUntil) {

    public RawTicket {
        id = requireText(id, "id");
        questionOrDescription = requireText(questionOrDescription, "questionOrDescription");
        resolution = resolution == null ? "" : noNul(resolution, "resolution");
        knowledgeSpace = optionalText(knowledgeSpace, "knowledgeSpace");
        productCode = optionalText(productCode, "productCode");
        region = optionalText(region, "region");
        channel = optionalText(channel, "channel");
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }

    /** Convenience constructor for sources without validity columns. */
    public RawTicket(String id, String questionOrDescription, String resolution, Instant updatedAt,
                     Instant createdAt, String knowledgeSpace, String productCode, String region,
                     String channel) {
        this(id, questionOrDescription, resolution, updatedAt, createdAt, knowledgeSpace,
                productCode, region, channel, null, null);
    }

    /** Timestamp used for dedupe tie-breaking: updatedAt, then createdAt, then epoch. */
    public Instant lastActivityAt() {
        if (updatedAt != null) {
            return updatedAt;
        }
        return createdAt != null ? createdAt : Instant.EPOCH;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return noNul(value, name);
    }

    private static String optionalText(String value, String name) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return noNul(value, name).strip();
    }

    private static String noNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
        return value;
    }
}
