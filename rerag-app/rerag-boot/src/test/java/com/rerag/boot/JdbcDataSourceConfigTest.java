package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

class JdbcDataSourceConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(JdbcDataSourceConfig.class);

    @Test
    void memoryModeDoesNotCreateADataSource() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(DataSource.class);
        });
    }

    @Test
    void normalizedJdbcModeBuildsHikariDataSource() {
        runner.withPropertyValues(
                        "rerag.persistence.mode= JDBC ",
                        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/rerag",
                        "spring.datasource.username=rerag",
                        "spring.datasource.password=rerag",
                        "spring.datasource.hikari.initialization-fail-timeout=-1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DataSource.class);
                    assertThat(context).hasSingleBean(PlatformTransactionManager.class);
                });
    }

    @Test
    void jdbcModeBuildsHikariDataSourceAndTransactionManager() {
        runner.withPropertyValues(
                        "rerag.persistence.mode=jdbc",
                        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/rerag",
                        "spring.datasource.username=rerag",
                        "spring.datasource.password=rerag",
                        "spring.datasource.hikari.initialization-fail-timeout=-1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DataSource.class);
                    assertThat(context.getBean(DataSource.class))
                            .isInstanceOf(HikariDataSource.class);
                    assertThat(context).hasSingleBean(PlatformTransactionManager.class);
                });
    }
}
