package com.rerag.service.ticket;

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

class JdbcTicketSourceTest {

    private static final Instant T1 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant T2 = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant T3 = Instant.parse("2026-03-01T00:00:00Z");
    private static final Instant FROM = Instant.parse("2026-01-15T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-12-31T00:00:00Z");

    private JdbcTemplate jdbc;
    private JdbcTicketSource source;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:rerag_ticket_source_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE tickets ("
                + "id VARCHAR(64), description VARCHAR(512), resolution VARCHAR(512),"
                + " updated_at TIMESTAMP, created_at TIMESTAMP,"
                + " knowledge_space VARCHAR(64), product_code VARCHAR(64),"
                + " region VARCHAR(32), channel VARCHAR(32),"
                + " valid_from TIMESTAMP, valid_until TIMESTAMP)");
        insert("t1", "无法上网", "重启光猫", T1, T1, "retail", "A", "GE", "shop", FROM, UNTIL);
        insert("t2", "套餐变更", "提交流程", T2, T2, null, null, null, null, null, null);
        insert("t3", "账单问题", null, T3, T3, null, null, null, null, null, null);
        source = new JdbcTicketSource(jdbc, properties("tickets", "updated_at"));
    }

    @Test
    void fullReadMapsAllConfiguredColumns() {
        List<RawTicket> tickets = source.fetchTickets(null);

        assertThat(tickets).hasSize(3);
        RawTicket t1 = tickets.stream().filter(t -> t.id().equals("t1")).findFirst()
                .orElseThrow();
        assertThat(t1.questionOrDescription()).isEqualTo("无法上网");
        assertThat(t1.resolution()).isEqualTo("重启光猫");
        assertThat(t1.updatedAt()).isEqualTo(T1);
        assertThat(t1.createdAt()).isEqualTo(T1);
        assertThat(t1.knowledgeSpace()).isEqualTo("retail");
        assertThat(t1.dimensions()).containsEntry("product", "A")
                .containsEntry("region", "GE").containsEntry("channel", "shop");
        assertThat(t1.validFrom()).isEqualTo(FROM);
        assertThat(t1.validUntil()).isEqualTo(UNTIL);

        RawTicket t3 = tickets.stream().filter(t -> t.id().equals("t3")).findFirst()
                .orElseThrow();
        assertThat(t3.resolution()).isEmpty();
        assertThat(t3.knowledgeSpace()).isNull();
        assertThat(t3.dimensions()).isEmpty();
    }

    @Test
    void incrementalReadFiltersStrictlyAfterSinceWithBoundParameter() {
        List<RawTicket> tickets = source.fetchTickets(T2);

        assertThat(tickets).extracting(RawTicket::id).containsExactly("t3");
        assertThat(source.fetchTickets(T3)).isEmpty();
    }

    @Test
    void sourceWithoutUpdatedAtColumnAlwaysDoesFullRead() {
        JdbcTicketSource fullOnly = new JdbcTicketSource(jdbc, properties("tickets", null));

        assertThat(fullOnly.fetchTickets(T2)).hasSize(3);
    }

    @Test
    void selectSqlIsWrappedAndCursorIsBound() {
        TicketProperties selectConfig = selectProperties(
                "SELECT id, description, resolution, updated_at, created_at, knowledge_space,"
                        + " product_code, region, channel, valid_from, valid_until FROM tickets",
                "updated_at");
        JdbcTicketSource selectSource = new JdbcTicketSource(jdbc, selectConfig);

        List<RawTicket> tickets = selectSource.fetchTickets(T2);

        assertThat(tickets).extracting(RawTicket::id).containsExactly("t3");
    }

    @Test
    void sinceIsBoundAsTimestampAndQueryTimeoutIsApplied() throws Exception {
        RecordingJdbcTemplate recording = new RecordingJdbcTemplate(jdbc.getDataSource());
        JdbcTicketSource recordingSource = new JdbcTicketSource(recording,
                properties("tickets", "updated_at", null, 7, 1_000));

        recordingSource.fetchTickets(T2);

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
        JdbcTicketSource limited = new JdbcTicketSource(jdbc,
                properties("tickets", "updated_at", null, 30, 2));

        assertThatThrownBy(() -> limited.fetchTickets(null))
                .isInstanceOf(TicketMappingException.class)
                .hasMessageContaining("maxRows");
    }

    @Test
    void invalidRowIsRejectedWithMappingException() {
        jdbc.update("INSERT INTO tickets(id, description, resolution, updated_at)"
                + " VALUES (?, ?, ?, ?)", "bad", null, "x", Timestamp.from(T3));

        assertThatThrownBy(() -> source.fetchTickets(null))
                .isInstanceOf(TicketMappingException.class)
                .hasMessageContaining("description");
    }

    @Test
    void missingConfiguredColumnIsRejectedWithMappingException() {
        TicketProperties selectConfig = selectProperties(
                "SELECT id, description FROM tickets", "updated_at");
        JdbcTicketSource selectSource = new JdbcTicketSource(jdbc, selectConfig);

        assertThatThrownBy(() -> selectSource.fetchTickets(null))
                .isInstanceOf(TicketMappingException.class)
                .hasMessageContaining("resolution");
    }

    @Test
    void ticketTextContainingSqlSyntaxIsReturnedAsPlainData() {
        jdbc.update("INSERT INTO tickets(id, description, resolution, updated_at)"
                        + " VALUES (?, ?, ?, ?)",
                "t4", "'; DROP TABLE tickets; --", "x' OR '1'='1", Timestamp.from(T3));

        List<RawTicket> tickets = source.fetchTickets(null);

        assertThat(tickets).anySatisfy(ticket -> {
            assertThat(ticket.id()).isEqualTo("t4");
            assertThat(ticket.questionOrDescription()).isEqualTo("'; DROP TABLE tickets; --");
            assertThat(ticket.resolution()).isEqualTo("x' OR '1'='1");
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tickets", Integer.class))
                .isEqualTo(4);
    }

    @Test
    void rejectsUnsafeQueryConfigurationWhenConstructedFromRawProperties() {
        assertThatThrownBy(() -> new TicketProperties("helpdesk", null,
                "DELETE FROM tickets", "id", "description", "resolution", null, null, null,
                Map.of("product", "product_code"), null, null, "retail",
                Map.of("product", "A"), null, null, null, 0, 0, 0.7, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void insert(String id, String description, String resolution, Instant updatedAt,
                        Instant createdAt, String knowledgeSpace, String productCode, String region,
                        String channel, Instant validFrom, Instant validUntil) {
        jdbc.update("INSERT INTO tickets(id, description, resolution, updated_at, created_at,"
                        + " knowledge_space, product_code, region, channel, valid_from,"
                        + " valid_until) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, description, resolution, Timestamp.from(updatedAt), Timestamp.from(createdAt),
                knowledgeSpace, productCode, region, channel,
                validFrom == null ? null : Timestamp.from(validFrom),
                validUntil == null ? null : Timestamp.from(validUntil));
    }

    private static TicketProperties properties(String table, String updatedAtColumn) {
        return properties(table, updatedAtColumn, null, 30, 100_000);
    }

    private static TicketProperties selectProperties(String selectSql, String updatedAtColumn) {
        return new TicketProperties("helpdesk", null, selectSql, "id", "description",
                "resolution", updatedAtColumn, "created_at", "knowledge_space",
                Map.of("product", "product_code", "region", "region", "channel", "channel"),
                "valid_from", "valid_until", "retail",
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null, null,
                30, 100_000, 0.7, false);
    }

    private static TicketProperties properties(String table, String updatedAtColumn,
                                               String selectSql, int timeout, int maxRows) {
        return new TicketProperties("helpdesk", table, selectSql, "id", "description",
                "resolution", updatedAtColumn, "created_at", "knowledge_space",
                Map.of("product", "product_code", "region", "region", "channel", "channel"),
                "valid_from", "valid_until", "retail",
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null, null,
                timeout, maxRows, 0.7, false);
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
