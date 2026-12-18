package com.rerag.service.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcBusinessDbSourceTest {

    private static final Instant T1 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant T2 = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant T3 = Instant.parse("2026-03-01T00:00:00Z");

    private JdbcTemplate jdbc;
    private JdbcBusinessDbSource source;

    @BeforeEach
    void setUpDatabase() {
        String url = "jdbc:h2:mem:rerag_business_source_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE tariff ("
                + "product VARCHAR(32), region VARCHAR(16), channel VARCHAR(16),"
                + " price INT, updated_at TIMESTAMP)");
        insert("A", "GE", "shop", 30, T1);
        insert("B", "GE", "shop", 40, T2);
        insert("C", "GE", "web", 50, T3);
        source = new JdbcBusinessDbSource(jdbc);
    }

    @Test
    void fullReadReturnsEveryRowWhenSinceIsNull() {
        List<Map<String, Object>> rows = source.fetchRows(config(null), null);

        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(row -> row.get("PRODUCT"))
                .containsExactlyInAnyOrder("A", "B", "C");
    }

    @Test
    void incrementalReadReturnsOnlyRowsUpdatedStrictlyAfterSince() {
        List<Map<String, Object>> rows = source.fetchRows(config("updated_at"), T2);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("PRODUCT")).isEqualTo("C");

        assertThat(source.fetchRows(config("updated_at"), T3)).isEmpty();
    }

    @Test
    void sourceWithoutUpdatedAtColumnAlwaysDoesAFullRead() {
        List<Map<String, Object>> rows = source.fetchRows(config(null), T2);

        assertThat(rows).hasSize(3);
    }

    @Test
    void incrementalReadAlsoWorksWithSelectSqlByWrappingTheConfiguredQuery() {
        BusinessDbSourceConfig selectConfig = new BusinessDbSourceConfig(
                "tariff", null,
                "SELECT product, region, channel, price, updated_at FROM tariff",
                List.of("product", "region", "channel"),
                "产品：{product}",
                Map.of("product", "product", "region", "region", "channel", "channel"),
                null, null, null, null, "updated_at", "retail", null, 0, 0);

        List<Map<String, Object>> rows = source.fetchRows(selectConfig, T2);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("PRODUCT")).isEqualTo("C");
    }

    @Test
    void sinceIsBoundAsAParameterAndQueryTimeoutIsAppliedToPreparedStatement() throws Exception {
        RecordingJdbcTemplate recording = new RecordingJdbcTemplate(jdbc.getDataSource());
        JdbcBusinessDbSource recordingSource = new JdbcBusinessDbSource(recording);

        recordingSource.fetchRows(config("updated_at", 7, 1_000), T2);

        assertThat(recording.sqls).singleElement().satisfies(sql -> {
            assertThat(sql).contains("updated_at > ?");
            assertThat(sql).doesNotContain("2026-02-01");
        });
        assertThat(recording.setters).hasSize(1);
        AtomicInteger timeout = new AtomicInteger(-1);
        Map<Integer, Object> bound = new HashMap<>();
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if ("setQueryTimeout".equals(method.getName())) {
                        timeout.set((Integer) args[0]);
                        return null;
                    }
                    if ("setObject".equals(method.getName())) {
                        bound.put((Integer) args[0], args[1]);
                        return null;
                    }
                    Class<?> returnType = method.getReturnType();
                    if (returnType == boolean.class) {
                        return false;
                    }
                    if (returnType == int.class) {
                        return 0;
                    }
                    if (returnType == long.class) {
                        return 0L;
                    }
                    return null;
                });
        recording.setters.get(0).setValues(ps);

        assertThat(timeout.get()).isEqualTo(7);
        assertThat(bound.get(1)).isInstanceOf(Timestamp.class);
        assertThat(((Timestamp) bound.get(1)).toInstant()).isEqualTo(T2);
    }

    @Test
    void rejectsQueriesReturningMoreThanMaxRows() {
        assertThatThrownBy(() -> source.fetchRows(config("updated_at", 30, 2), null))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("maxRows");

        assertThat(source.fetchRows(config("updated_at", 30, 3), null)).hasSize(3);
    }

    private void insert(String product, String region, String channel, int price, Instant updated) {
        jdbc.update("INSERT INTO tariff(product, region, channel, price, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?)",
                product, region, channel, price, Timestamp.from(updated));
    }

    private static BusinessDbSourceConfig config(String updatedAtColumn) {
        return config(updatedAtColumn, 30, 100_000);
    }

    private static BusinessDbSourceConfig config(String updatedAtColumn, int timeout, int maxRows) {
        return new BusinessDbSourceConfig("tariff", "tariff", null,
                List.of("product", "region", "channel"), "产品：{product}",
                Map.of("product", "product", "region", "region", "channel", "channel"),
                null, null, null, null, updatedAtColumn, "retail", null, timeout, maxRows);
    }

    private static final class RecordingJdbcTemplate extends JdbcTemplate {
        private final List<String> sqls = new ArrayList<>();
        private final List<PreparedStatementSetter> setters = new ArrayList<>();

        private RecordingJdbcTemplate(javax.sql.DataSource dataSource) {
            super(dataSource);
        }

        @Override
        public void query(String sql, PreparedStatementSetter pss, RowCallbackHandler rch) {
            sqls.add(sql);
            setters.add(pss);
            super.query(sql, pss, rch);
        }
    }
}
