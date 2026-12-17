package com.rerag.service.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SqlQueryValidatorTest {

    @Test
    void requireIdentifierTrimsSurroundingWhitespace() {
        assertThat(SqlQueryValidator.requireIdentifier("  id_1$  ", "column"))
                .isEqualTo("id_1$");
        assertThat(SqlQueryValidator.optionalIdentifier(" description ", "column"))
                .isEqualTo("description");
    }

    @Test
    void requireIdentifierStillRejectsUnsafeIdentifiers() {
        assertThatThrownBy(() -> SqlQueryValidator.requireIdentifier("id; DROP TABLE t", "col"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("col");
        assertThatThrownBy(() -> SqlQueryValidator.requireIdentifier("  ", "col"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("col");
    }

    @Test
    void optionalTextNulMessageIncludesFieldName() {
        assertThatThrownBy(() -> SqlQueryValidator.optionalText("a\0b", "productCode"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("productCode")
                .hasMessageContaining("NUL");
        assertThat(SqlQueryValidator.optionalText("   ", "productCode")).isNull();
        assertThat(SqlQueryValidator.optionalText(" value ", "productCode")).isEqualTo("value");
    }

    @Test
    void rejectsSqlThatStartsWithAQuotedLiteralBeforeSelect() {
        assertThatThrownBy(() -> SqlQueryValidator.validateSelectSql(
                "'literal' SELECT * FROM tickets"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SELECT");
        assertThatThrownBy(() -> SqlQueryValidator.validateSelectSql(
                "\"literal\" SELECT * FROM tickets"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SELECT");
        assertThatThrownBy(() -> SqlQueryValidator.validateSelectSql(
                "   'literal' SELECT * FROM tickets"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> SqlQueryValidator.validateSelectSql(
                "SELECT * FROM tickets WHERE note = 'DELETE; UPDATE'"))
                .doesNotThrowAnyException();
    }
}
