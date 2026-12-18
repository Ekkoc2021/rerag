package com.rerag.service.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class TicketPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void appliesDefaults() {
        TicketProperties properties = valid().build();

        assertThat(properties.minConfidence()).isEqualTo(0.7);
        assertThat(properties.queryTimeoutSeconds()).isEqualTo(30);
        assertThat(properties.maxRows()).isEqualTo(100_000);
        assertThat(properties.failOnTicketError()).isFalse();
        assertThat(properties.textTemplate())
                .isEqualTo("问题：{question}\n原因：{cause}\n解决方案：{solution}");
        assertThat(properties.documentId()).isEqualTo("tickets-helpdesk");
        assertThat(properties.sourceId()).isEqualTo("helpdesk");
    }

    @Test
    void bindsFromReragTicketsProperties() {
        runner.withPropertyValues(
                        "rerag.tickets.source-id=helpdesk",
                        "rerag.tickets.table=tickets",
                        "rerag.tickets.id-column=id",
                        "rerag.tickets.question-column=description",
                        "rerag.tickets.resolution-column=resolution",
                        "rerag.tickets.updated-at-column=updated_at",
                        "rerag.tickets.created-at-column=created_at",
                        "rerag.tickets.knowledge-space-column=space",
                        "rerag.tickets.dimension-columns.product=product",
                        "rerag.tickets.dimension-columns.region=region",
                        "rerag.tickets.dimension-columns.channel=channel",
                        "rerag.tickets.valid-from-column=valid_from",
                        "rerag.tickets.valid-until-column=valid_until",
                        "rerag.tickets.knowledge-space=retail",
                        "rerag.tickets.dimensions.product=A",
                        "rerag.tickets.dimensions.region=GE",
                        "rerag.tickets.dimensions.channel=shop",
                        "rerag.tickets.valid-from=2026-01-01T00:00:00Z",
                        "rerag.tickets.valid-until=2027-01-01T00:00:00Z",
                        "rerag.tickets.min-confidence=0.85",
                        "rerag.tickets.query-timeout-seconds=5",
                        "rerag.tickets.max-rows=20",
                        "rerag.tickets.fail-on-ticket-error=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    TicketProperties properties = context.getBean(TicketProperties.class);
                    assertThat(properties.sourceId()).isEqualTo("helpdesk");
                    assertThat(properties.table()).isEqualTo("tickets");
                    assertThat(properties.idColumn()).isEqualTo("id");
                    assertThat(properties.questionColumn()).isEqualTo("description");
                    assertThat(properties.resolutionColumn()).isEqualTo("resolution");
                    assertThat(properties.updatedAtColumn()).isEqualTo("updated_at");
                    assertThat(properties.createdAtColumn()).isEqualTo("created_at");
                    assertThat(properties.knowledgeSpace()).isEqualTo("retail");
                    assertThat(properties.dimensionColumns())
                            .containsEntry("product", "product")
                            .containsEntry("region", "region")
                            .containsEntry("channel", "channel");
                    assertThat(properties.dimensions()).containsEntry("product", "A")
                            .containsEntry("region", "GE").containsEntry("channel", "shop");
                    assertThat(properties.validFrom())
                            .isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
                    assertThat(properties.minConfidence()).isEqualTo(0.85);
                    assertThat(properties.queryTimeoutSeconds()).isEqualTo(5);
                    assertThat(properties.maxRows()).isEqualTo(20);
                    assertThat(properties.failOnTicketError()).isTrue();
                });
    }

    @Test
    void requiresExactlyOneOfTableOrSelectSql() {
        assertThatThrownBy(() -> valid().table(null).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table");
        assertThatThrownBy(() -> valid().selectSql("SELECT * FROM tickets").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table");
    }

    @Test
    void rejectsUnsafeSqlAndUnsafeIdentifiers() {
        assertRejected(valid().table(null).selectSql("DELETE FROM tickets"));
        assertRejected(valid().table(null).selectSql("SELECT * FROM tickets; DROP TABLE tickets"));
        assertRejected(valid().table(null).selectSql("SELECT * FROM tickets -- comment"));
        assertRejected(valid().table("tickets; DROP TABLE tickets"));
        assertRejected(valid().idColumn("id; DROP"));
        assertRejected(valid().questionColumn("description or 1=1"));

        TicketProperties safe = valid().table(null)
                .selectSql("SELECT * FROM tickets WHERE note = 'DELETE; UPDATE'").build();
        assertThat(safe.selectSql()).contains("DELETE; UPDATE");
    }

    @Test
    void rejectsMissingRequiredMappingsAndScopeDefaults() {
        assertRejected(valid().sourceId(null));
        assertRejected(valid().sourceId("bad id"));
        assertRejected(valid().idColumn(" "));
        assertRejected(valid().questionColumn(null));
        assertRejected(valid().resolutionColumn(""));
        assertRejected(valid().knowledgeSpace(" "));
        assertRejected(valid().dimensionColumns(Map.of("product", " ")));
        assertRejected(valid().dimensionColumns(Map.of("Product", "product")));
        assertRejected(valid().dimensions(Map.of("product", " ")));
        assertRejected(valid().dimensions(Map.of("Product", "A")));
        assertRejected(valid().minConfidence(-0.1));
        assertRejected(valid().minConfidence(1.1));
        assertRejected(valid().minConfidence(Double.NaN));
        assertRejected(valid().queryTimeoutSeconds(-1));
        assertRejected(valid().maxRows(-1));
        assertRejected(valid().textTemplate("问题：{question} {unknown}"));
        assertRejected(valid().textTemplate("问题：{question"));
        assertRejected(valid().validFrom(Instant.parse("2027-01-01T00:00:00Z"))
                .validUntil(Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    void rejectsNulInTextValues() {
        assertThatThrownBy(() -> valid().dimensions(Map.of("product", "A\0B")).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("product")
                .hasMessageContaining("NUL");
        assertThatThrownBy(() -> valid().table("tickets\0").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table")
                .hasMessageContaining("NUL");
        assertRejected(valid().textTemplate("问题：{question}\0"));
    }

    private static void assertRejected(Builder builder) {
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class);
    }

    private static Builder valid() {
        return new Builder();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TicketProperties.class)
    static class PropertiesConfig {
    }

    private static final class Builder {
        private String sourceId = "helpdesk";
        private String table = "tickets";
        private String selectSql;
        private String idColumn = "id";
        private String questionColumn = "description";
        private String resolutionColumn = "resolution";
        private String updatedAtColumn = "updated_at";
        private String createdAtColumn;
        private String knowledgeSpaceColumn;
        private Map<String, String> dimensionColumns = Map.of();
        private String validFromColumn;
        private String validUntilColumn;
        private String knowledgeSpace = "retail";
        private Map<String, String> dimensions = Map.of();
        private Instant validFrom;
        private Instant validUntil;
        private String textTemplate;
        private int queryTimeoutSeconds;
        private int maxRows;
        private Double minConfidence;
        private boolean failOnTicketError;

        Builder sourceId(String value) {
            sourceId = value;
            return this;
        }

        Builder table(String value) {
            table = value;
            return this;
        }

        Builder selectSql(String value) {
            selectSql = value;
            return this;
        }

        Builder idColumn(String value) {
            idColumn = value;
            return this;
        }

        Builder questionColumn(String value) {
            questionColumn = value;
            return this;
        }

        Builder resolutionColumn(String value) {
            resolutionColumn = value;
            return this;
        }

        Builder knowledgeSpace(String value) {
            knowledgeSpace = value;
            return this;
        }

        Builder dimensionColumns(Map<String, String> value) {
            dimensionColumns = value;
            return this;
        }

        Builder dimensions(Map<String, String> value) {
            dimensions = value;
            return this;
        }

        Builder validFrom(Instant value) {
            validFrom = value;
            return this;
        }

        Builder validUntil(Instant value) {
            validUntil = value;
            return this;
        }

        Builder textTemplate(String value) {
            textTemplate = value;
            return this;
        }

        Builder queryTimeoutSeconds(int value) {
            queryTimeoutSeconds = value;
            return this;
        }

        Builder maxRows(int value) {
            maxRows = value;
            return this;
        }

        Builder minConfidence(double value) {
            minConfidence = value;
            return this;
        }

        TicketProperties build() {
            return new TicketProperties(sourceId, table, selectSql, idColumn, questionColumn,
                    resolutionColumn, updatedAtColumn, createdAtColumn, knowledgeSpaceColumn,
                    dimensionColumns, validFromColumn, validUntilColumn, knowledgeSpace,
                    dimensions, validFrom, validUntil, textTemplate, queryTimeoutSeconds, maxRows,
                    minConfidence, failOnTicketError);
        }
    }
}
