package com.rerag.service.ticket;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

/**
 * JDBC implementation of {@link TicketSource} for a configured table or single read-only SELECT.
 * The query text comes only from validated {@link TicketProperties}; the optional incremental
 * cursor is bound as a {@code ?} parameter, never interpolated. Each statement receives the
 * configured query timeout and a row count above {@code maxRows} fails before any snapshot is
 * published.
 *
 * <p>Limitations: configured SQL is administrator-trusted configuration and should run under a
 * read-only database account; no CTE/{@code WITH} queries or multiple statements are accepted.
 */
public final class JdbcTicketSource implements TicketSource {

    private final JdbcTemplate jdbcTemplate;
    private final TicketProperties properties;
    private final RowMapper<Map<String, Object>> rowMapper = new ColumnMapRowMapper();

    public JdbcTicketSource(JdbcTemplate jdbcTemplate, TicketProperties properties) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public JdbcTicketSource(DataSource dataSource, TicketProperties properties) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), properties);
    }

    @Override
    public List<RawTicket> fetchTickets(Instant since) {
        String sql = querySql(since);
        Object[] args = since != null && properties.updatedAtColumn() != null
                ? new Object[] {Timestamp.from(since)} : null;
        List<RawTicket> tickets = new ArrayList<>();
        PreparedStatementSetter setter = statement -> {
            statement.setQueryTimeout(properties.queryTimeoutSeconds());
            if (args != null) {
                statement.setObject(1, args[0]);
            }
        };
        jdbcTemplate.query(sql, setter, resultSet -> {
            if (tickets.size() >= properties.maxRows()) {
                throw new TicketMappingException(
                        "Ticket query exceeded maxRows=" + properties.maxRows());
            }
            Map<String, Object> row = rowMapper.mapRow(resultSet, tickets.size() + 1);
            tickets.add(mapRow(row));
        });
        return List.copyOf(tickets);
    }

    private String querySql(Instant since) {
        String baseSql = properties.selectSql() != null
                ? "SELECT * FROM (" + properties.selectSql() + ") rerag_ticket_src"
                : "SELECT * FROM " + properties.table();
        if (since != null && properties.updatedAtColumn() != null) {
            return baseSql + " WHERE " + properties.updatedAtColumn() + " > ?";
        }
        return baseSql;
    }

    private RawTicket mapRow(Map<String, Object> row) {
        RowAccessor accessor = new RowAccessor(row);
        String id = requiredString(accessor, properties.idColumn(), "id");
        String question = requiredString(accessor, properties.questionColumn(), "question");
        String resolution = resolution(accessor, properties.resolutionColumn());
        Instant updatedAt = optionalTimestamp(accessor, properties.updatedAtColumn(), "updatedAt");
        Instant createdAt = optionalTimestamp(accessor, properties.createdAtColumn(), "createdAt");
        String knowledgeSpace = optionalString(accessor, properties.knowledgeSpaceColumn(),
                "knowledgeSpace");
        Map<String, String> dimensions = new LinkedHashMap<>();
        for (Map.Entry<String, String> mapping : properties.dimensionColumns().entrySet()) {
            String value = optionalString(accessor, mapping.getValue(),
                    "dimensions." + mapping.getKey());
            if (value != null) {
                dimensions.put(mapping.getKey(), value);
            }
        }
        Instant validFrom = optionalTimestamp(accessor, properties.validFromColumn(), "validFrom");
        Instant validUntil = optionalTimestamp(accessor, properties.validUntilColumn(),
                "validUntil");
        try {
            return new RawTicket(id, question, resolution, updatedAt, createdAt, knowledgeSpace,
                    dimensions, validFrom, validUntil);
        } catch (IllegalArgumentException failure) {
            throw new TicketMappingException(
                    "Ticket row " + safeId(id) + " is invalid: " + failure.getMessage(), failure);
        }
    }

    private static String requiredString(RowAccessor accessor, String column, String field) {
        Object value = requiredValue(accessor, column, field);
        String text = String.valueOf(value);
        if (text.isBlank()) {
            throw new TicketMappingException(
                    "Required column " + column + " (" + field + ") is blank");
        }
        return text;
    }

    private static String resolution(RowAccessor accessor, String column) {
        if (!accessor.contains(column)) {
            throw new TicketMappingException(
                    "Column " + column + " (resolution) is missing from row");
        }
        Object value = accessor.get(column);
        return value == null ? "" : String.valueOf(value);
    }

    private static Object requiredValue(RowAccessor accessor, String column, String field) {
        if (!accessor.contains(column)) {
            throw new TicketMappingException(
                    "Column " + column + " (" + field + ") is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            throw new TicketMappingException(
                    "Required column " + column + " (" + field + ") is null");
        }
        return value;
    }

    private static String optionalString(RowAccessor accessor, String column, String field) {
        if (column == null) {
            return null;
        }
        if (!accessor.contains(column)) {
            throw new TicketMappingException(
                    "Column " + column + " (" + field + ") is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text.strip();
    }

    private static Instant optionalTimestamp(RowAccessor accessor, String column, String field) {
        if (column == null) {
            return null;
        }
        if (!accessor.contains(column)) {
            throw new TicketMappingException(
                    "Column " + column + " (" + field + ") is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            return null;
        }
        try {
            return toInstant(value);
        } catch (RuntimeException failure) {
            throw new TicketMappingException(
                    "Column " + column + " is not a valid timestamp: " + value, failure);
        }
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof ZonedDateTime zonedDateTime) {
            return zonedDateTime.toInstant();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.sql.Date sqlDate) {
            return sqlDate.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        }
        if (value instanceof LocalDate localDate) {
            return localDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.util.Date date) {
            return Instant.ofEpochMilli(date.getTime());
        }
        if (value instanceof String text) {
            return parseTextInstant(text);
        }
        throw new IllegalArgumentException("Unsupported timestamp type: " + value.getClass());
    }

    private static Instant parseTextInstant(String value) {
        String text = value.strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Blank timestamp");
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // Try offset/local/date formats below.
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try local formats below.
        }
        try {
            return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
            // Try date-only format below.
        }
        return LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static String safeId(String id) {
        if (id == null) {
            return "<unknown>";
        }
        String trimmed = id.strip();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    /** Case-insensitive lookup over JDBC column labels (H2 uppercases unquoted aliases). */
    private static final class RowAccessor {
        private final Map<String, Object> exact = new HashMap<>();
        private final Map<String, Object> lower = new HashMap<>();

        private RowAccessor(Map<String, Object> row) {
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                exact.putIfAbsent(entry.getKey(), entry.getValue());
                lower.putIfAbsent(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }

        boolean contains(String column) {
            return exact.containsKey(column)
                    || lower.containsKey(column.toLowerCase(Locale.ROOT));
        }

        Object get(String column) {
            if (exact.containsKey(column)) {
                return exact.get(column);
            }
            return lower.get(column.toLowerCase(Locale.ROOT));
        }
    }
}
