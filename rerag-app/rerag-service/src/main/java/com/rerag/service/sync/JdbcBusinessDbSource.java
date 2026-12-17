package com.rerag.service.sync;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

/**
 * JDBC implementation of {@link BusinessDbSource}. Only the validated read-only query built from
 * a {@link BusinessDbSourceConfig} is executed. The incremental cursor is always passed as a bound
 * parameter; no caller-supplied value is interpolated into SQL text. Each statement gets the
 * configured query timeout, and rows beyond the configured maximum fail the read before any
 * snapshot is published.
 *
 * <p>The SQL itself should run under a read-only database account (or a read-only connection) as
 * configured by the deployment; this adapter validates SQL and uses bound parameters but does not
 * change database privileges.
 */
public final class JdbcBusinessDbSource implements BusinessDbSource {

    private final JdbcTemplate jdbcTemplate;

    public JdbcBusinessDbSource(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    public JdbcBusinessDbSource(DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    @Override
    public List<Map<String, Object>> fetchRows(BusinessDbSourceConfig sourceConfig, Instant since) {
        Objects.requireNonNull(sourceConfig, "sourceConfig");
        String baseSql = baseSql(sourceConfig);
        if (since != null && sourceConfig.updatedAtColumn() != null) {
            String incrementalSql = wrapQuery(baseSql, sourceConfig) + " WHERE "
                    + sourceConfig.updatedAtColumn() + " > ?";
            return query(incrementalSql, new Object[] {Timestamp.from(since)}, sourceConfig);
        }
        return query(baseSql, null, sourceConfig);
    }

    private List<Map<String, Object>> query(String sql, Object[] args,
                                            BusinessDbSourceConfig sourceConfig) {
        List<Map<String, Object>> rows = new ArrayList<>();
        RowMapper<Map<String, Object>> rowMapper = new ColumnMapRowMapper();
        PreparedStatementSetter setter = statement -> {
            statement.setQueryTimeout(sourceConfig.queryTimeoutSeconds());
            if (args != null) {
                for (int index = 0; index < args.length; index++) {
                    statement.setObject(index + 1, args[index]);
                }
            }
        };
        jdbcTemplate.query(sql, setter, resultSet -> {
            if (rows.size() >= sourceConfig.maxRows()) {
                throw new BusinessDbMappingException(
                        "Business DB query exceeded maxRows=" + sourceConfig.maxRows());
            }
            rows.add(rowMapper.mapRow(resultSet, rows.size() + 1));
        });
        return rows;
    }

    private static String baseSql(BusinessDbSourceConfig sourceConfig) {
        return sourceConfig.selectSql() != null
                ? sourceConfig.selectSql()
                : "SELECT * FROM " + sourceConfig.table();
    }

    private static String wrapQuery(String baseSql, BusinessDbSourceConfig sourceConfig) {
        return sourceConfig.selectSql() != null
                ? "SELECT * FROM (" + baseSql + ") rerag_business_src"
                : baseSql;
    }
}
