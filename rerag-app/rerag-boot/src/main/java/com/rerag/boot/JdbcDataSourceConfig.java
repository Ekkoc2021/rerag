package com.rerag.boot;

import com.rerag.service.config.JdbcPersistenceCondition;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Builds the JDBC datasource only when JDBC persistence is selected ({@code rerag.persistence.mode}
 * trimmed and case-insensitively equal to {@code jdbc}). {@link ReragApplication} excludes Spring
 * Boot's {@code DataSourceAutoConfiguration} globally so memory-mode deployments can start without
 * a database; this configuration binds {@code spring.datasource} through
 * {@link DataSourceProperties}, constructs a {@link HikariDataSource} directly (without
 * re-importing the excluded auto-configuration), and enables annotation-driven transaction
 * management.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(JdbcPersistenceCondition.class)
@EnableConfigurationProperties(DataSourceProperties.class)
@EnableTransactionManagement
public class JdbcDataSourceConfig {

    @Bean
    @ConditionalOnMissingBean(DataSource.class)
    @ConfigurationProperties(prefix = "spring.datasource.hikari")
    public HikariDataSource dataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    @ConditionalOnMissingBean(PlatformTransactionManager.class)
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
