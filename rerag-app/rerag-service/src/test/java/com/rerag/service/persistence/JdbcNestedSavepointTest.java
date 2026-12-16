package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcNestedSavepointTest {

    @Test
    void duplicateInsertRollsBackNestedSavepointThenRetriesOuterUpdate() {
        DriverManagerDataSource raw = new DriverManagerDataSource(
                "jdbc:h2:mem:rerag_savepoint;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        raw.setDriverClassName("org.h2.Driver");
        Tracker tracker = new Tracker();
        TrackingDataSource dataSource = new TrackingDataSource(raw, tracker);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("CREATE TABLE test_row (id INT PRIMARY KEY)");
        jdbcTemplate.update("INSERT INTO test_row (id) VALUES (1)");

        DataSourceTransactionManager transactionManager =
                new DataSourceTransactionManager(dataSource);
        TransactionTemplate nestedTemplate = JdbcNestedUpsert.nestedTemplate(transactionManager);
        AtomicInteger updateCalls = new AtomicInteger();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            JdbcNestedUpsert.insertOrRetryOuterUpdate(nestedTemplate,
                    () -> updateCalls.getAndIncrement() == 0 ? 0 : 1,
                    () -> jdbcTemplate.update("INSERT INTO test_row (id) VALUES (1)"));
            jdbcTemplate.update("INSERT INTO test_row (id) VALUES (2)");
        });

        assertThat(tracker.savepoints).hasPositiveValue();
        assertThat(tracker.savepointRollbacks).hasPositiveValue();
        assertThat(updateCalls).hasValue(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM test_row", Integer.class))
                .isEqualTo(2);
    }

    private static final class Tracker {
        private final AtomicInteger savepoints = new AtomicInteger();
        private final AtomicInteger savepointRollbacks = new AtomicInteger();
    }

    private static final class TrackingDataSource implements DataSource {

        private final DataSource delegate;
        private final Tracker tracker;

        private TrackingDataSource(DataSource delegate, Tracker tracker) {
            this.delegate = delegate;
            this.tracker = tracker;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrap(delegate.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrap(delegate.getConnection(username, password));
        }

        private Connection wrap(Connection connection) {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if ("setSavepoint".equals(method.getName())) {
                            tracker.savepoints.incrementAndGet();
                        }
                        if ("rollback".equals(method.getName()) && args != null
                                && args.length == 1 && args[0] instanceof Savepoint) {
                            tracker.savepointRollbacks.incrementAndGet();
                        }
                        try {
                            return args == null ? method.invoke(connection)
                                    : method.invoke(connection, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getLogger("rerag-test");
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }
    }
}
