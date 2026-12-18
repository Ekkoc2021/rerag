package com.rerag.service.sync;

import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.sql.SqlQueryValidator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * snapshot metadata uses an empty dimensions map; applicability is configured per row through
 * {@code dimensionColumns} (dimension name to column name).
 */
public record BusinessDbSourceConfig(
        String id,
        String table,
        String selectSql,
        List<String> primaryKeyColumns,
        String textTemplate,
        Map<String, String> dimensionColumns,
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

    private static final Pattern PLACEHOLDER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    public BusinessDbSourceConfig {
        id = SqlQueryValidator.requireResourceId(id, "id");
        table = SqlQueryValidator.optionalText(table, "table");
        selectSql = SqlQueryValidator.optionalText(selectSql, "selectSql");
        if ((table == null) == (selectSql == null)) {
            throw new IllegalArgumentException(
                    "Configure either table or selectSql for business source " + id);
        }
        if (table != null) {
            SqlQueryValidator.validateQualifiedIdentifier(table, "table");
        }
        if (selectSql != null) {
            SqlQueryValidator.validateSelectSql(selectSql);
        }
        primaryKeyColumns = normalizePrimaryKey(primaryKeyColumns);
        textTemplate = SqlQueryValidator.requireText(textTemplate, "textTemplate");
        validateTemplate(textTemplate);
        dimensionColumns = normalizeDimensionColumns(dimensionColumns);
        validFromColumn = SqlQueryValidator.optionalIdentifier(validFromColumn, "validFromColumn");
        validUntilColumn = SqlQueryValidator.optionalIdentifier(validUntilColumn, "validUntilColumn");
        trustLevelColumn = SqlQueryValidator.optionalIdentifier(trustLevelColumn, "trustLevelColumn");
        trustLevelDefault = trustLevelDefault == null ? TrustLevel.OFFICIAL : trustLevelDefault;
        updatedAtColumn = SqlQueryValidator.optionalIdentifier(updatedAtColumn, "updatedAtColumn");
        knowledgeSpace = SqlQueryValidator.requireResourceId(knowledgeSpace, "knowledgeSpace");
        documentId = documentId == null ? id
                : SqlQueryValidator.requireResourceId(documentId, "documentId");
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

    private static Map<String, String> normalizeDimensionColumns(Map<String, String> columns) {
        if (columns == null || columns.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : columns.entrySet()) {
            String dimension = entry.getKey();
            if (dimension == null || dimension.isBlank()) {
                throw new IllegalArgumentException(
                        "dimensionColumns must not contain a blank dimension name");
            }
            String key = dimension.strip();
            Dimensions.requireValidKey(key);
            String column = SqlQueryValidator.requireIdentifier(entry.getValue(),
                    "dimensionColumns." + key);
            normalized.put(key, column);
        }
        return Collections.unmodifiableMap(normalized);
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
                SqlQueryValidator.requireIdentifier(column, "primaryKeyColumns");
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
}
