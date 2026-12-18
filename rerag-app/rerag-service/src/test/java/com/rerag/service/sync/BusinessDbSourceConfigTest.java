package com.rerag.service.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class BusinessDbSourceConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void defaultsDocumentIdToSourceIdAndTrustLevelToOfficial() {
        BusinessDbSourceConfig config = new BusinessDbSourceConfig(
                "tariff", "TARIFF", null, List.of("product", "region", "channel"),
                "产品：{product}", Map.of("product", "product", "region", "region",
                        "channel", "channel"), null, null,
                null, null, null, "retail", null, 0, 0);

        assertThat(config.documentId()).isEqualTo("tariff");
        assertThat(config.trustLevelDefault()).isEqualTo(TrustLevel.OFFICIAL);
        assertThat(config.primaryKeyColumns()).containsExactly("product", "region", "channel");
        assertThat(config.dimensionColumns()).containsEntry("product", "product")
                .containsEntry("region", "region").containsEntry("channel", "channel");
        assertThat(config.queryTimeoutSeconds()).isEqualTo(30);
        assertThat(config.maxRows()).isEqualTo(100_000);
    }

    @Test
    void trimsIdsAndRejectsIllegalCharset() {
        BusinessDbSourceConfig config = validConfigBuilder()
                .id(" tariff ")
                .documentId(" doc_1-2 ")
                .knowledgeSpace(" retail ")
                .build();
        assertThat(config.id()).isEqualTo("tariff");
        assertThat(config.documentId()).isEqualTo("doc_1-2");
        assertThat(config.knowledgeSpace()).isEqualTo("retail");

        assertThatThrownBy(() -> validConfigBuilder().id("bad id").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
        assertThatThrownBy(() -> validConfigBuilder().id("bad:id").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().id("bad.id").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().id("a".repeat(65)).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().documentId("bad doc").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("documentId");
        assertThatThrownBy(() -> validConfigBuilder().knowledgeSpace("bad space").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("knowledgeSpace");
    }

    @Test
    void rejectsDuplicateDocumentIdsAcrossDifferentSources() {
        BusinessDbSourceConfig first = validConfigBuilder()
                .id("tariff").documentId("shared").build();
        BusinessDbSourceConfig second = validConfigBuilder()
                .id("error-code").documentId("shared").build();

        assertThatThrownBy(() -> new BusinessDbProperties(List.of(first, second)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("documentId");
        assertThat(new BusinessDbProperties(List.of(first,
                validConfigBuilder().id("error-code").build())).sources()).hasSize(2);
    }

    @Test
    void validatesQueryProtectionLimits() {
        BusinessDbSourceConfig explicit = validConfigBuilder()
                .queryTimeoutSeconds(5).maxRows(20).build();
        assertThat(explicit.queryTimeoutSeconds()).isEqualTo(5);
        assertThat(explicit.maxRows()).isEqualTo(20);
        assertThat(validConfigBuilder().queryTimeoutSeconds(0).maxRows(0).build()
                .queryTimeoutSeconds()).isEqualTo(30);
        assertThatThrownBy(() -> validConfigBuilder().queryTimeoutSeconds(-1).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("queryTimeoutSeconds");
        assertThatThrownBy(() -> validConfigBuilder().maxRows(-1).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxRows");
    }

    @Test
    void acceptsCompositePrimaryKeyAsACommaSeparatedString() {
        BusinessDbSourceConfig config = validConfigBuilder()
                .primaryKeyColumns("product, region,channel")
                .build();

        assertThat(config.primaryKeyColumns()).containsExactly("product", "region", "channel");
    }

    @Test
    void rejectsBlankIdentityAndRequiredMappingFields() {
        assertThatThrownBy(() -> validConfigBuilder().id(" ").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
        assertThatThrownBy(() -> validConfigBuilder().knowledgeSpace("").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("knowledgeSpace");
        assertThatThrownBy(() -> validConfigBuilder().documentId(" ").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("documentId");
        assertThatThrownBy(() -> validConfigBuilder().textTemplate(" ").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("textTemplate");
        assertThatThrownBy(() -> validConfigBuilder()
                .dimensionColumns(Map.of("product", " ")).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dimensionColumns");
        assertThatThrownBy(() -> validConfigBuilder()
                .dimensionColumns(Map.of("Product", "product")).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Product");
        assertThatThrownBy(() -> validConfigBuilder().primaryKeyColumns(List.of()).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("primaryKey");
        assertThatThrownBy(() -> validConfigBuilder().primaryKeyColumns(List.of("product", " ")).build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresExactlyOneOfTableOrSelectSql() {
        assertThatThrownBy(() -> validConfigBuilder().table(null).selectSql(null).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("table");
        assertThatThrownBy(() -> validConfigBuilder().table("TARIFF")
                .selectSql("SELECT * FROM TARIFF").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("table");
    }

    @Test
    void rejectsUnsafeSqlAndNonSelectQueries() {
        assertSelectSqlRejected("DELETE FROM tariff");
        assertSelectSqlRejected("UPDATE tariff SET price = 0");
        assertSelectSqlRejected("INSERT INTO tariff VALUES (1)");
        assertSelectSqlRejected("SELECT * FROM tariff; DROP TABLE tariff");
        assertSelectSqlRejected("SELECT * FROM tariff FOR UPDATE");
        assertSelectSqlRejected("SELECT * INTO other FROM tariff");
        assertSelectSqlRejected("SELECT * FROM tariff -- comment");
        assertSelectSqlRejected("SELECT * FROM tariff /* comment */");
        assertSelectSqlRejected("SELECT * FROM tariff WHERE note = 'a';");
        assertSelectSqlRejected(" ");

        BusinessDbSourceConfig config = validConfigBuilder()
                .table(null)
                .selectSql("SELECT * FROM tariff WHERE note = 'DELETE; UPDATE'")
                .build();
        assertThat(config.selectSql()).isNotBlank();
    }

    @Test
    void rejectsUnsafeIdentifiersAndMalformedTemplatePlaceholders() {
        assertThatThrownBy(() -> validConfigBuilder().table("tariff; DROP TABLE tariff").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder()
                .dimensionColumns(Map.of("product", "product; DROP")).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().validFromColumn("valid from").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().textTemplate("产品：{product").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().textTemplate("产品：}").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().textTemplate("产品：{}").build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNulCharactersAndDuplicateSourceIds() {
        assertThatThrownBy(() -> validConfigBuilder().id("tar\0iff").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validConfigBuilder().textTemplate("产品：{product}\0").build())
                .isInstanceOf(IllegalArgumentException.class);
        BusinessDbSourceConfig config = validConfigBuilder().build();
        assertThatThrownBy(() -> new BusinessDbProperties(List.of(config, config)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate");
        assertThatThrownBy(() -> new BusinessDbProperties(Arrays.asList(config, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bindsSourcesFromReragBusinessDbSourcesProperties() {
        runner.withPropertyValues(
                        "rerag.business-db.sources[0].id=tariff",
                        "rerag.business-db.sources[0].table=TARIFF",
                        "rerag.business-db.sources[0].primary-key-columns=product,region,channel",
                        "rerag.business-db.sources[0].text-template=产品：{product}；地区：{region}",
                        "rerag.business-db.sources[0].dimension-columns.product=product",
                        "rerag.business-db.sources[0].dimension-columns.region=region",
                        "rerag.business-db.sources[0].dimension-columns.channel=channel",
                        "rerag.business-db.sources[0].valid-from-column=valid_from",
                        "rerag.business-db.sources[0].valid-until-column=valid_until",
                        "rerag.business-db.sources[0].updated-at-column=updated_at",
                        "rerag.business-db.sources[0].knowledge-space=retail",
                        "rerag.business-db.sources[0].query-timeout-seconds=5",
                        "rerag.business-db.sources[0].max-rows=20")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    BusinessDbProperties properties = context.getBean(BusinessDbProperties.class);
                    assertThat(properties.sources()).hasSize(1);
                    BusinessDbSourceConfig config = properties.source("tariff").orElseThrow();
                    assertThat(config.documentId()).isEqualTo("tariff");
                    assertThat(config.primaryKeyColumns())
                            .containsExactly("product", "region", "channel");
                    assertThat(config.trustLevelDefault()).isEqualTo(TrustLevel.OFFICIAL);
                    assertThat(config.textTemplate()).isEqualTo("产品：{product}；地区：{region}");
                    assertThat(config.dimensionColumns())
                            .containsEntry("product", "product")
                            .containsEntry("region", "region")
                            .containsEntry("channel", "channel");
                    assertThat(config.queryTimeoutSeconds()).isEqualTo(5);
                    assertThat(config.maxRows()).isEqualTo(20);
                });
    }

    @Test
    void failsFastWhenAConfiguredSourceMissesRequiredMappings() {
        runner.withPropertyValues(
                        "rerag.business-db.sources[0].id=tariff",
                        "rerag.business-db.sources[0].table=TARIFF",
                        "rerag.business-db.sources[0].primary-key-columns=product",
                        "rerag.business-db.sources[0].dimension-columns.product=product",
                        "rerag.business-db.sources[0].knowledge-space=retail")
                .run(context -> assertThat(context).hasFailed());
    }

    private static void assertSelectSqlRejected(String sql) {
        assertThatThrownBy(() -> validConfigBuilder().table(null).selectSql(sql).build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ConfigBuilder validConfigBuilder() {
        return new ConfigBuilder();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BusinessDbProperties.class)
    static class PropertiesConfig {
    }

    /** Test-only builder that mirrors the production record constructor. */
    private static final class ConfigBuilder {
        private String id = "tariff";
        private String table = "TARIFF";
        private String selectSql;
        private List<String> primaryKeyColumns = List.of("product", "region", "channel");
        private String textTemplate = "产品：{product}；地区：{region}；渠道：{channel}；月费：{price} GEL";
        private Map<String, String> dimensionColumns = Map.of(
                "product", "product", "region", "region", "channel", "channel");
        private String validFromColumn = "valid_from";
        private String validUntilColumn = "valid_until";
        private String trustLevelColumn;
        private TrustLevel trustLevelDefault = TrustLevel.OFFICIAL;
        private String updatedAtColumn = "updated_at";
        private String knowledgeSpace = "retail";
        private String documentId;
        private int queryTimeoutSeconds;
        private int maxRows;

        ConfigBuilder id(String value) {
            this.id = value;
            return this;
        }

        ConfigBuilder table(String value) {
            this.table = value;
            return this;
        }

        ConfigBuilder selectSql(String value) {
            this.selectSql = value;
            return this;
        }

        ConfigBuilder primaryKeyColumns(List<String> value) {
            this.primaryKeyColumns = value;
            return this;
        }

        ConfigBuilder primaryKeyColumns(String value) {
            this.primaryKeyColumns = value == null ? null
                    : Arrays.stream(value.split(",")).map(String::strip).toList();
            return this;
        }

        ConfigBuilder textTemplate(String value) {
            this.textTemplate = value;
            return this;
        }

        ConfigBuilder dimensionColumns(Map<String, String> value) {
            this.dimensionColumns = value;
            return this;
        }

        ConfigBuilder validFromColumn(String value) {
            this.validFromColumn = value;
            return this;
        }

        ConfigBuilder validUntilColumn(String value) {
            this.validUntilColumn = value;
            return this;
        }

        ConfigBuilder trustLevelDefault(TrustLevel value) {
            this.trustLevelDefault = value;
            return this;
        }

        ConfigBuilder knowledgeSpace(String value) {
            this.knowledgeSpace = value;
            return this;
        }

        ConfigBuilder documentId(String value) {
            this.documentId = value;
            return this;
        }

        ConfigBuilder queryTimeoutSeconds(int value) {
            this.queryTimeoutSeconds = value;
            return this;
        }

        ConfigBuilder maxRows(int value) {
            this.maxRows = value;
            return this;
        }

        BusinessDbSourceConfig build() {
            return new BusinessDbSourceConfig(id, table, selectSql, primaryKeyColumns,
                    textTemplate, dimensionColumns,
                    validFromColumn, validUntilColumn, trustLevelColumn, trustLevelDefault,
                    updatedAtColumn, knowledgeSpace, documentId, queryTimeoutSeconds, maxRows);
        }
    }
}
