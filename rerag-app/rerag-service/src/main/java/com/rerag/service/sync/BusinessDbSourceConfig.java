package com.rerag.service.sync;

import com.rerag.service.retrieval.TrustLevel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Configuration for one read-only business-table source. Every value is validated up front so a
 * bad configuration fails at startup/binding time rather than during a sync.
 *
 * <p>The text template uses strict {@code {column}} placeholders resolved against the query
 * result; placeholders are plain text rendering, never SQL. Incremental reads filter the configured
 * {@code updatedAtColumn} with a bound {@code ?} parameter, never by interpolating caller values.
 *
 * <p>Limitations: only single {@code SELECT} statements or a table/view name are supported;
 * {@code WITH}/CTE queries are rejected. {@code selectSql} is administrator-trusted configuration,
 * not user input, and should be paired with a read-only database account (ideally a read-only
 * JDBC connection). Incremental cursors are supported by the source port but not persisted yet,
 * so a partial incremental result must not be published as a full snapshot. There is no catalog,
 * scheduler, content-fingerprint skip or HTTP trigger integration yet. The structured document
 * snapshot metadata uses a {@code "*"} document-level scope sentinel that does not enter
 * retrieval (applicability is per chunk); wiring structured snapshots into the document catalog
 * later must handle that sentinel.
 */
public record BusinessDbSourceConfig(
        String id,
        String table,
        String selectSql,
        List<String> primaryKeyColumns,
        String textTemplate,
        String productCodeColumn,
        String regionColumn,
        String channelColumn,
        String validFromColumn,
        String validUntilColumn,
        String trustLevelColumn,
        TrustLevel trustLevelDefault,
        String updatedAtColumn,
        String knowledgeSpace,
        String documentId,
        int queryTimeoutSeconds,
        int maxRows) {

    public static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 30;
    public static final int DEFAULT_MAX_ROWS = 100_000;

    private static final Pattern IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern PLACEHOLDER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern RESOURCE_ID =
            Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> FORBIDDEN_SQL_WORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE", "UPSERT",
            "DROP", "ALTER", "CREATE", "TRUNCATE", "GRANT", "REVOKE",
            "CALL", "EXECUTE", "EXEC", "COPY", "INTO", "SET",
            "LOAD", "ATTACH", "DETACH", "PRAGMA", "BACKUP", "SHUTDOWN",
            "RUNSCRIPT", "SCRIPT");

    public BusinessDbSourceConfig {
        id = requireResourceId(id, "id");
        table = optionalText(table);
        selectSql = optionalText(selectSql);
        if ((table == null) == (selectSql == null)) {
            throw new IllegalArgumentException(
                    "Configure either table or selectSql for business source " + id);
        }
        if (table != null) {
            validateQualifiedIdentifier(table, "table");
        }
        if (selectSql != null) {
            validateSelectSql(selectSql);
        }
        primaryKeyColumns = normalizePrimaryKey(primaryKeyColumns);
        textTemplate = requireText(textTemplate, "textTemplate");
        validateTemplate(textTemplate);
        productCodeColumn = requireIdentifier(productCodeColumn, "productCodeColumn");
        regionColumn = requireIdentifier(regionColumn, "regionColumn");
        channelColumn = requireIdentifier(channelColumn, "channelColumn");
        validFromColumn = optionalIdentifier(validFromColumn, "validFromColumn");
        validUntilColumn = optionalIdentifier(validUntilColumn, "validUntilColumn");
        trustLevelColumn = optionalIdentifier(trustLevelColumn, "trustLevelColumn");
        trustLevelDefault = trustLevelDefault == null ? TrustLevel.OFFICIAL : trustLevelDefault;
        updatedAtColumn = optionalIdentifier(updatedAtColumn, "updatedAtColumn");
        knowledgeSpace = requireResourceId(knowledgeSpace, "knowledgeSpace");
        documentId = documentId == null ? id : requireResourceId(documentId, "documentId");
        if (queryTimeoutSeconds == 0) {
            queryTimeoutSeconds = DEFAULT_QUERY_TIMEOUT_SECONDS;
        } else if (queryTimeoutSeconds < 0) {
            throw new IllegalArgumentException("queryTimeoutSeconds must be positive");
        }
        if (maxRows == 0) {
            maxRows = DEFAULT_MAX_ROWS;
        } else if (maxRows < 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
    }

    private static String requireResourceId(String value, String name) {
        String stripped = requireText(value, name).strip();
        if (!RESOURCE_ID.matcher(stripped).matches()) {
            throw new IllegalArgumentException(
                    name + " must match [A-Za-z0-9_-]{1,64}: " + value);
        }
        return stripped;
    }

    private static List<String> normalizePrimaryKey(List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("primaryKeyColumns must not be empty");
        }
        List<String> normalized = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String entry : columns) {
            if (entry == null || entry.isBlank()) {
                throw new IllegalArgumentException("primaryKeyColumns must not contain blank");
            }
            for (String part : entry.split(",", -1)) {
                String column = part.strip();
                requireIdentifier(column, "primaryKeyColumns");
                if (!seen.add(column.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException(
                            "primaryKeyColumns contains duplicate column: " + column);
                }
                normalized.add(column);
            }
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("primaryKeyColumns must not be empty");
        }
        return List.copyOf(normalized);
    }

    private static String requireIdentifier(String value, String name) {
        String normalized = requireText(value, name);
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
        }
        return normalized;
    }

    private static String optionalIdentifier(String value, String name) {
        String normalized = optionalText(value);
        if (normalized == null) {
            return null;
        }
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
        }
        return normalized;
    }

    private static void validateQualifiedIdentifier(String value, String name) {
        String[] parts = value.split("\\.", -1);
        if (parts.length > 3) {
            throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
        }
        for (String part : parts) {
            if (!IDENTIFIER.matcher(part).matches()) {
                throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
            }
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        requireNoNul(value, name);
        return value;
    }

    private static String optionalText(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        requireNoNul(value, "value");
        return value.strip();
    }

    private static void requireNoNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
    }

    private static void validateTemplate(String template) {
        int index = 0;
        while (index < template.length()) {
            char current = template.charAt(index);
            if (current == '{') {
                int close = template.indexOf('}', index + 1);
                if (close < 0) {
                    throw new IllegalArgumentException("textTemplate has an unclosed placeholder");
                }
                String name = template.substring(index + 1, close);
                if (!PLACEHOLDER.matcher(name).matches()) {
                    throw new IllegalArgumentException(
                            "textTemplate has an invalid placeholder: {" + name + "}");
                }
                index = close + 1;
            } else if (current == '}') {
                throw new IllegalArgumentException("textTemplate has an unmatched closing brace");
            } else {
                index++;
            }
        }
    }

    private static void validateSelectSql(String sql) {
        int length = sql.length();
        int index = 0;
        boolean firstWord = true;
        while (index < length) {
            char current = sql.charAt(index);
            if (current == '\'') {
                index = skipQuoted(sql, index, '\'');
                continue;
            }
            if (current == '"') {
                index = skipQuoted(sql, index, '"');
                continue;
            }
            if (current == ';') {
                throw new IllegalArgumentException(
                        "selectSql must be a single SELECT statement without ';'");
            }
            if (current == '-' && index + 1 < length && sql.charAt(index + 1) == '-') {
                throw new IllegalArgumentException("selectSql must not contain SQL comments");
            }
            if (current == '/' && index + 1 < length && sql.charAt(index + 1) == '*') {
                throw new IllegalArgumentException("selectSql must not contain SQL comments");
            }
            if (Character.isLetter(current) || current == '_') {
                int start = index;
                while (index < length && isWordPart(sql.charAt(index))) {
                    index++;
                }
                String word = sql.substring(start, index).toUpperCase(Locale.ROOT);
                if (firstWord) {
                    if (!"SELECT".equals(word)) {
                        throw new IllegalArgumentException(
                                "selectSql must start with SELECT: " + sql);
                    }
                    firstWord = false;
                } else if (FORBIDDEN_SQL_WORDS.contains(word)) {
                    throw new IllegalArgumentException(
                            "selectSql contains a forbidden SQL keyword: " + word);
                }
                continue;
            }
            if (firstWord && !Character.isWhitespace(current)) {
                throw new IllegalArgumentException("selectSql must start with SELECT");
            }
            index++;
        }
        if (firstWord) {
            throw new IllegalArgumentException("selectSql must start with SELECT");
        }
    }

    private static boolean isWordPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '$';
    }

    private static int skipQuoted(String sql, int start, char quote) {
        int index = start + 1;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        throw new IllegalArgumentException("selectSql has an unterminated quoted literal");
    }
}
