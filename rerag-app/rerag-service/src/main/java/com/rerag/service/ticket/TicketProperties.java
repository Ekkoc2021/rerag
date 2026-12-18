package com.rerag.service.ticket;

import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.sql.SqlQueryValidator;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds the optional historical-ticket connector from {@code rerag.tickets.*}. Every value is
 * validated while binding so a bad mapping, unsafe SQL or missing source default fails at startup.
 *
 * <p>Column mappings are safe SQL identifiers; the cursor is always bound as a parameter, never
 * interpolated into SQL. {@code knowledgeSpace} is required and source default {@code dimensions}
 * supply fallback dimensions for every evidence chunk; {@code dimensionColumns} map dimension
 * names to optional per-row columns. A ticket may override dimensions and validity; a ticket-level
 * {@code knowledgeSpace} override is only accepted when it equals the source default, because a
 * single document snapshot can only carry one knowledge space. Schema validation runs during
 * publishing against the target knowledge space's schema.
 *
 * <p>There are no credential fields here: the JDBC connection is supplied by the application's
 * {@code DataSource}/{@code JdbcTemplate}, so this record contains no secret and its default
 * {@code toString()} exposes none. The text template supports only the {@code {question}},
 * {@code {cause}} and {@code {solution}} placeholders.
 */
@ConfigurationProperties(prefix = "rerag.tickets")
public record TicketProperties(
        String sourceId,
        String table,
        String selectSql,
        String idColumn,
        String questionColumn,
        String resolutionColumn,
        String updatedAtColumn,
        String createdAtColumn,
        String knowledgeSpaceColumn,
        Map<String, String> dimensionColumns,
        String validFromColumn,
        String validUntilColumn,
        String knowledgeSpace,
        Map<String, String> dimensions,
        Instant validFrom,
        Instant validUntil,
        String textTemplate,
        int queryTimeoutSeconds,
        int maxRows,
        Double minConfidence,
        boolean failOnTicketError) {

    public static final String DEFAULT_TEXT_TEMPLATE =
            "问题：{question}\n原因：{cause}\n解决方案：{solution}";
    public static final double DEFAULT_MIN_CONFIDENCE = 0.7;
    public static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 30;
    public static final int DEFAULT_MAX_ROWS = 100_000;

    private static final Set<String> TEMPLATE_PLACEHOLDERS =
            Set.of("question", "cause", "solution");
    private static final Pattern PLACEHOLDER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    public TicketProperties {
        sourceId = SqlQueryValidator.requireResourceId(sourceId, "sourceId");
        table = SqlQueryValidator.optionalText(table, "table");
        selectSql = SqlQueryValidator.optionalText(selectSql, "selectSql");
        if ((table == null) == (selectSql == null)) {
            throw new IllegalArgumentException(
                    "Configure exactly one of table or selectSql for ticket source " + sourceId);
        }
        if (table != null) {
            SqlQueryValidator.validateQualifiedIdentifier(table, "table");
        }
        if (selectSql != null) {
            SqlQueryValidator.validateSelectSql(selectSql);
        }
        idColumn = SqlQueryValidator.requireIdentifier(idColumn, "idColumn");
        questionColumn = SqlQueryValidator.requireIdentifier(questionColumn, "questionColumn");
        resolutionColumn = SqlQueryValidator.requireIdentifier(resolutionColumn,
                "resolutionColumn");
        updatedAtColumn = SqlQueryValidator.optionalIdentifier(updatedAtColumn, "updatedAtColumn");
        createdAtColumn = SqlQueryValidator.optionalIdentifier(createdAtColumn, "createdAtColumn");
        knowledgeSpaceColumn = SqlQueryValidator.optionalIdentifier(knowledgeSpaceColumn,
                "knowledgeSpaceColumn");
        dimensionColumns = normalizeDimensionColumns(dimensionColumns);
        validFromColumn = SqlQueryValidator.optionalIdentifier(validFromColumn, "validFromColumn");
        validUntilColumn = SqlQueryValidator.optionalIdentifier(validUntilColumn, "validUntilColumn");
        knowledgeSpace = SqlQueryValidator.requireResourceId(knowledgeSpace, "knowledgeSpace");
        dimensions = dimensions == null ? Map.of() : Dimensions.of(dimensions);
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
        if (textTemplate == null || textTemplate.isBlank()) {
            textTemplate = DEFAULT_TEXT_TEMPLATE;
        } else {
            textTemplate = SqlQueryValidator.requireText(textTemplate, "textTemplate");
            validateTemplate(textTemplate);
        }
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
        if (minConfidence == null) {
            minConfidence = DEFAULT_MIN_CONFIDENCE;
        } else if (!Double.isFinite(minConfidence) || minConfidence < 0.0
                || minConfidence > 1.0) {
            throw new IllegalArgumentException("minConfidence must be within [0, 1]");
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

    /** Document snapshot id derived from the configured source id. */
    public String documentId() {
        return "tickets-" + sourceId;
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
                if (!PLACEHOLDER.matcher(name).matches()
                        || !TEMPLATE_PLACEHOLDERS.contains(name)) {
                    throw new IllegalArgumentException(
                            "textTemplate has an unsupported placeholder: {" + name + "}");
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
