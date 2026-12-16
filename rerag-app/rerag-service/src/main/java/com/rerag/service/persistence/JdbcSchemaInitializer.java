package com.rerag.service.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptException;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * Applies the persistent schema once per context. The schema script uses
 * {@code CREATE TABLE/INDEX IF NOT EXISTS}, so running it against an already initialized database
 * is safe and idempotent.
 *
 * <p>Known limitations: this is an idempotent bootstrap, not a migration system. Schema changes
 * are not versioned or tracked in a migration table, so future column/table changes need an
 * external migration step. Concurrent startup of multiple application instances can also race on
 * DDL: {@code IF NOT EXISTS} is not a cross-instance lock, and databases may still report a
 * duplicate-object error depending on timing, so initialize before scaling out or tolerate a
 * startup retry.
 */
public final class JdbcSchemaInitializer {

    public static final String DEFAULT_SCHEMA_RESOURCE = "db/schema-postgresql.sql";

    public JdbcSchemaInitializer(DataSource dataSource) {
        this(dataSource, DEFAULT_SCHEMA_RESOURCE);
    }

    public JdbcSchemaInitializer(DataSource dataSource, String schemaResource) {
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(schemaResource, "schemaResource");
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(schemaResource));
        } catch (SQLException | ScriptException failure) {
            throw new IllegalStateException(
                    "Failed to initialize schema from " + schemaResource, failure);
        }
    }
}
