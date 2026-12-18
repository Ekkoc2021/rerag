package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.rerag.service.config.JdbcPersistenceConfig;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.InMemoryDocumentCatalog;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.InMemoryTraceStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class JdbcPersistenceConfigTest {

    private static final String H2_URL = "jdbc:h2:mem:rerag_config_test"
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestDataSourceConfig.class);

    @Test
    void modeAbsentRegistersNoJdbcAdapters() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(JdbcTemplate.class);
            assertThat(context).doesNotHaveBean(DocumentVersionStore.class);
            assertThat(context).doesNotHaveBean(DocumentCatalog.class);
            assertThat(context).doesNotHaveBean(TraceStore.class);
            assertThat(context).doesNotHaveBean(JdbcSchemaInitializer.class);
        });
    }

    @Test
    void jdbcModeRegistersAdaptersAndInitializesTheSchema() {
        runner.withUserConfiguration(JdbcPersistenceConfig.class)
                .withPropertyValues("rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(JdbcTemplate.class);
                    assertThat(context).hasSingleBean(JdbcSchemaInitializer.class);
                    assertThat(context).hasSingleBean(DocumentVersionStore.class);
                    assertThat(context).hasSingleBean(DocumentCatalog.class);
                    assertThat(context).hasSingleBean(TraceStore.class);

                    DocumentVersionStore versions = context.getBean(DocumentVersionStore.class);
                    versions.record("config-doc", 1, Set.of("c1"));
                    assertThat(versions.chunkIds("config-doc", 1)).contains(Set.of("c1"));

                    DocumentCatalog catalog = context.getBean(DocumentCatalog.class);
                    DocumentMetadata metadata = new DocumentMetadata("config-doc", 1, "retail",
                            TrustLevel.OFFICIAL,
                            Map.of("product", "A", "region", "GE", "channel", "shop"),
                            null, null);
                    catalog.save(metadata, Set.of("c1"), Instant.parse("2026-06-01T00:00:00Z"));
                    assertThat(catalog.find("config-doc", 1)).isPresent();

                    TraceStore traces = context.getBean(TraceStore.class);
                    Instant now = Instant.parse("2026-06-01T00:00:00Z");
                    AnswerTrace trace = new AnswerTrace("config-trace", "alice",
                            List.of("retail"), "问题？",
                            Map.of("product", "A", "region", "GE", "channel", "shop"), now,
                            "ANSWER_READY", null, false, 1, false, 1, 1L, now);
                    traces.save(trace);
                    assertThat(traces.find("config-trace")).contains(trace);
                });
    }

    @Test
    void customAdapterBeansWinOverTheJdbcDefaults() {
        runner.withUserConfiguration(CustomAdaptersConfig.class, JdbcPersistenceConfig.class)
                .withPropertyValues("rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DocumentVersionStore.class);
                    assertThat(context).hasSingleBean(DocumentCatalog.class);
                    assertThat(context).hasSingleBean(TraceStore.class);
                    assertThat(context.getBean(DocumentVersionStore.class))
                            .isSameAs(CustomAdaptersConfig.VERSIONS);
                    assertThat(context.getBean(DocumentCatalog.class))
                            .isSameAs(CustomAdaptersConfig.CATALOG);
                    assertThat(context.getBean(TraceStore.class))
                            .isSameAs(CustomAdaptersConfig.TRACES);
                });
    }

    @Test
    void schemaInitializationIsIdempotentAcrossContextStarts() {
        runner.withUserConfiguration(JdbcPersistenceConfig.class)
                .withPropertyValues("rerag.persistence.mode=jdbc")
                .run(context -> {
                    DocumentVersionStore versions = context.getBean(DocumentVersionStore.class);
                    versions.record("idem-doc", 1, Set.of("c1"));
                    assertThat(versions.chunkIds("idem-doc", 1)).contains(Set.of("c1"));
                });
        runner.withUserConfiguration(JdbcPersistenceConfig.class)
                .withPropertyValues("rerag.persistence.mode=jdbc")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @ImportAutoConfiguration(MybatisPlusAutoConfiguration.class)
    static class TestDataSourceConfig {

        @Bean
        DataSource dataSource() {
            DriverManagerDataSource dataSource =
                    new DriverManagerDataSource(H2_URL, "sa", "");
            dataSource.setDriverClassName("org.h2.Driver");
            return dataSource;
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomAdaptersConfig {

        static final DocumentVersionStore VERSIONS = new InMemoryDocumentVersionStore();
        static final DocumentCatalog CATALOG = new InMemoryDocumentCatalog();
        static final TraceStore TRACES = new InMemoryTraceStore(5);

        @Bean
        DocumentVersionStore customVersionStore() {
            return VERSIONS;
        }

        @Bean
        DocumentCatalog customCatalog() {
            return CATALOG;
        }

        @Bean
        TraceStore customTraceStore() {
            return TRACES;
        }
    }
}
