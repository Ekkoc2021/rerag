package com.rerag.service.sync;

import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Maps query rows to evidence chunks. Placeholders in the configured text template are strict:
 * unknown columns or null values fail the whole mapping instead of producing partial text. A
 * template that renders to blank text is also rejected with {@link BusinessDbMappingException}.
 *
 * <p>Structured chunk ids use an unambiguous namespace: {@code "db:" + sourceId + ":" +
 * Base64URL(JSON array of primary key values)}. Delimiter characters in primary key values cannot
 * collide, and the {@code db:} prefix cannot collide with parser ids of the form
 * {@code documentId:parserChunkId}. The citation anchor keeps a readable {@code row:...} form.
 *
 * <p>Zoneless JDBC/Java time values ({@link LocalDate}, {@link LocalDateTime},
 * {@code java.sql.Date}, and zoneless ISO strings) are interpreted as UTC; {@link Instant},
 * {@link Timestamp}, {@link OffsetDateTime} and {@link ZonedDateTime} keep their own instant.
 */
public final class BusinessDbRowMapper {

    private static final String KEY_SEPARATOR = "|";

    public List<IndexedChunk> mapRows(BusinessDbSourceConfig source, DocumentMetadata metadata,
                                      List<Map<String, Object>> rows) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(rows, "rows");
        List<IndexedChunk> chunks = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            chunks.add(mapRow(source, metadata, row));
        }
        return List.copyOf(chunks);
    }

    public IndexedChunk mapRow(BusinessDbSourceConfig source, DocumentMetadata metadata,
                               Map<String, Object> row) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(metadata, "metadata");
        if (row == null) {
            throw new BusinessDbMappingException("Row must not be null");
        }
        RowAccessor accessor = new RowAccessor(row);
        List<String> primaryKeyValues = primaryKeyValues(source, accessor);
        String primaryKeyText = String.join(KEY_SEPARATOR, primaryKeyValues);
        Map<String, String> dimensions = rowDimensions(source, accessor, primaryKeyText);
        Instant validFrom = parseValidity(source.validFromColumn(), "validFrom", accessor);
        Instant validUntil = parseValidity(source.validUntilColumn(), "validUntil", accessor);
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new BusinessDbMappingException(
                    "validUntil must be after validFrom for row " + primaryKeyText);
        }
        TrustLevel trust = resolveTrust(source, accessor);
        String text = renderTemplate(source.textTemplate(), accessor);
        if (text.isBlank()) {
            throw new BusinessDbMappingException(
                    "Rendered text must not be blank for row " + primaryKeyText);
        }
        String chunkId = chunkId(source.id(), primaryKeyValues);
        EvidenceHit hit = new EvidenceHit(chunkId, metadata.version(), "row:" + primaryKeyText,
                text, dimensions, validFrom, validUntil, trust);
        return new IndexedChunk(hit, metadata.knowledgeSpace());
    }

    /**
     * 读取“业务维度键 -> 行内列名”的配置，把该行映射成通用维度 Map。
     * 配置中的每个维度列都必填（缺失/为 null/空白都会让整行失败），因为缺少适用范围的行无法安全参与检索；
     * 映射对列名大小写不敏感，键和值再交给 {@link Dimensions#of(Map)} 做键名、去空白、长度校验。
     * 若配置了多个不同维度键指向同一列，各自独立取值并按维度键稳定排序。
     */
    private static Map<String, String> rowDimensions(BusinessDbSourceConfig source,
                                                     RowAccessor accessor,
                                                     String primaryKeyText) {
        Map<String, String> dimensions = new LinkedHashMap<>();
        for (Map.Entry<String, String> mapping : source.dimensionColumns().entrySet()) {
            String value = requiredApplicability(mapping.getValue(), mapping.getKey(), accessor);
            dimensions.put(mapping.getKey(), value);
        }
        try {
            return Dimensions.of(dimensions);
        } catch (IllegalArgumentException failure) {
            throw new BusinessDbMappingException("Row " + primaryKeyText
                    + " has invalid applicability dimensions: " + failure.getMessage(), failure);
        }
    }

    private static List<String> primaryKeyValues(BusinessDbSourceConfig source,
                                                 RowAccessor accessor) {
        List<String> values = new ArrayList<>(source.primaryKeyColumns().size());
        for (String column : source.primaryKeyColumns()) {
            Object value = requiredValue(accessor, column, "primaryKey");
            String text = String.valueOf(value);
            if (text.isBlank()) {
                throw new BusinessDbMappingException(
                        "Primary key column " + column + " must not be blank");
            }
            requireNoNul(text, "primaryKey column " + column);
            values.add(text);
        }
        return values;
    }

    private static String chunkId(String sourceId, List<String> primaryKeyValues) {
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < primaryKeyValues.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            appendJsonString(json, primaryKeyValues.get(index));
        }
        json.append(']');
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(json.toString().getBytes(StandardCharsets.UTF_8));
        return "db:" + sourceId + ":" + encoded;
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        out.append('"');
    }

    private static String requiredApplicability(String column, String field, RowAccessor accessor) {
        Object value = requiredValue(accessor, column, field);
        String text = String.valueOf(value);
        if (text.isBlank()) {
            throw new BusinessDbMappingException(
                    "Required applicability column " + column + " must not be blank");
        }
        requireNoNul(text, field);
        return text.strip();
    }

    private static Object requiredValue(RowAccessor accessor, String column, String field) {
        if (!accessor.contains(column)) {
            throw new BusinessDbMappingException(
                    "Column " + column + " (" + field + ") is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            throw new BusinessDbMappingException(
                    "Required column " + column + " (" + field + ") is null");
        }
        return value;
    }

    private static Instant parseValidity(String column, String field, RowAccessor accessor) {
        if (column == null) {
            return null;
        }
        if (!accessor.contains(column)) {
            throw new BusinessDbMappingException(
                    "Column " + column + " (" + field + ") is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            return null;
        }
        requireNoNul(String.valueOf(value), field);
        try {
            return toInstant(value);
        } catch (RuntimeException failure) {
            throw new BusinessDbMappingException(
                    "Column " + column + " is not a valid timestamp: " + value, failure);
        }
    }

    /**
     * Converts JDBC/Java timestamp values to instants. Zoneless values ({@link LocalDate},
     * {@link LocalDateTime}, {@code java.sql.Date} and zoneless ISO strings) are interpreted in
     * UTC; {@link Timestamp} is an epoch-based instant.
     */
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

    private static TrustLevel resolveTrust(BusinessDbSourceConfig source, RowAccessor accessor) {
        String column = source.trustLevelColumn();
        if (column == null) {
            return source.trustLevelDefault();
        }
        if (!accessor.contains(column)) {
            throw new BusinessDbMappingException(
                    "Column " + column + " (trustLevel) is missing from row");
        }
        Object value = accessor.get(column);
        if (value == null) {
            return source.trustLevelDefault();
        }
        String text = String.valueOf(value).strip();
        if (text.isEmpty()) {
            return source.trustLevelDefault();
        }
        requireNoNul(text, "trustLevel");
        try {
            return TrustLevel.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new BusinessDbMappingException(
                    "Column " + column + " has an invalid trust level: " + value, failure);
        }
    }

    private static String renderTemplate(String template, RowAccessor accessor) {
        StringBuilder rendered = new StringBuilder(template.length());
        int index = 0;
        while (index < template.length()) {
            char current = template.charAt(index);
            if (current == '{') {
                int close = template.indexOf('}', index + 1);
                if (close < 0) {
                    throw new BusinessDbMappingException(
                            "Template has an unclosed placeholder at index " + index);
                }
                String name = template.substring(index + 1, close);
                if (!accessor.contains(name)) {
                    throw new BusinessDbMappingException(
                            "Unknown template placeholder {" + name + "}");
                }
                Object value = accessor.get(name);
                if (value == null) {
                    throw new BusinessDbMappingException(
                            "Missing value for template placeholder {" + name + "}");
                }
                String text = String.valueOf(value);
                requireNoNul(text, "template placeholder {" + name + "}");
                rendered.append(text);
                index = close + 1;
            } else if (current == '}') {
                throw new BusinessDbMappingException(
                        "Template has an unmatched closing brace at index " + index);
            } else {
                rendered.append(current);
                index++;
            }
        }
        return rendered.toString();
    }

    private static void requireNoNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new BusinessDbMappingException(name + " must not contain NUL");
        }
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
