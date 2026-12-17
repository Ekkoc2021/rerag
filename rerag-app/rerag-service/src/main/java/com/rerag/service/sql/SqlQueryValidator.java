package com.rerag.service.sql;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared, conservative validation for administrator-configured read-only SQL sources. Only single
 * {@code SELECT} statements or qualified table/view identifiers are accepted; comments, multiple
 * statements and data-modifying keywords are rejected. This is a defense-in-depth check for
 * configuration mistakes and is paired with bound parameters plus a read-only database account.
 */
public final class SqlQueryValidator {

    public static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    public static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    private static final Set<String> FORBIDDEN_SQL_WORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE", "UPSERT",
            "DROP", "ALTER", "CREATE", "TRUNCATE", "GRANT", "REVOKE",
            "CALL", "EXECUTE", "EXEC", "COPY", "INTO", "SET",
            "LOAD", "ATTACH", "DETACH", "PRAGMA", "BACKUP", "SHUTDOWN",
            "RUNSCRIPT", "SCRIPT");

    private SqlQueryValidator() {
    }

    public static String requireResourceId(String value, String name) {
        String stripped = requireText(value, name).strip();
        if (!RESOURCE_ID.matcher(stripped).matches()) {
            throw new IllegalArgumentException(
                    name + " must match [A-Za-z0-9_-]{1,64}: " + value);
        }
        return stripped;
    }

    public static String requireIdentifier(String value, String name) {
        String normalized = requireText(value, name).strip();
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
        }
        return normalized;
    }

    public static String optionalIdentifier(String value, String name) {
        String normalized = optionalText(value, name);
        if (normalized == null) {
            return null;
        }
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException(name + " is not a safe SQL identifier: " + value);
        }
        return normalized;
    }

    public static void validateQualifiedIdentifier(String value, String name) {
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

    public static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        requireNoNul(value, name);
        return value;
    }

    public static String optionalText(String value) {
        return optionalText(value, "value");
    }

    public static String optionalText(String value, String name) {
        if (value == null || value.isBlank()) {
            return null;
        }
        requireNoNul(value, name);
        return value.strip();
    }

    public static void requireNoNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
    }

    public static void validateSelectSql(String sql) {
        int length = sql.length();
        int index = 0;
        boolean firstWord = true;
        while (index < length) {
            char current = sql.charAt(index);
            if (current == '\'') {
                if (firstWord) {
                    throw new IllegalArgumentException("selectSql must start with SELECT");
                }
                index = skipQuoted(sql, index, '\'');
                continue;
            }
            if (current == '"') {
                if (firstWord) {
                    throw new IllegalArgumentException("selectSql must start with SELECT");
                }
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
