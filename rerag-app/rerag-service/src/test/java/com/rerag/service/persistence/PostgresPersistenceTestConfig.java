package com.rerag.service.persistence;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.rerag.service.config.JdbcPersistenceConfig;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Test wiring for the optional real PostgreSQL integration tests. Connection details come from
 * {@code RERAG_PG_URL}, {@code RERAG_PG_USER} and {@code RERAG_PG_PASSWORD}; tests using this
 * configuration are disabled while {@code RERAG_PG_URL} is absent.
 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement(proxyTargetClass = true)
@ImportAutoConfiguration(MybatisPlusAutoConfiguration.class)
@Import(JdbcPersistenceConfig.class)
public class PostgresPersistenceTestConfig {

    @Bean
    public DataSource dataSource() {
        String url = System.getenv("RERAG_PG_URL");
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("RERAG_PG_URL must be set");
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                System.getenv("RERAG_PG_USER"), System.getenv("RERAG_PG_PASSWORD"));
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    @Bean
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
