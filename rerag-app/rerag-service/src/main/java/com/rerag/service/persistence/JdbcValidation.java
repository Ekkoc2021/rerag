package com.rerag.service.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** Validation and JDBC/MyBatis value conversion shared by the PostgreSQL adapters. */
final class JdbcValidation {

    private JdbcValidation() {
    }

    static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new PersistenceValidationException(name + " must not be blank");
        }
        rejectNulIfPresent(value, name);
    }

    static void rejectNulIfPresent(String value, String name) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw new PersistenceValidationException(name + " must not contain NUL");
        }
    }

    static Instant truncateToMicros(Instant value) {
        return value == null ? null : value.truncatedTo(ChronoUnit.MICROS);
    }

    static OffsetDateTime offsetDateTime(Instant value) {
        return value == null ? null : truncateToMicros(value).atOffset(ZoneOffset.UTC);
    }

    static Instant instant(OffsetDateTime value) {
        return value == null ? null : truncateToMicros(value.toInstant());
    }

    static Instant instant(ResultSet resultSet, String column) throws SQLException {
        OffsetDateTime value = resultSet.getObject(column, OffsetDateTime.class);
        return instant(value);
    }
}
