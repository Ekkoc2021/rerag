package com.rerag.boot.iam;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@EnabledIfEnvironmentVariable(named = "RERAG_PG_URL", matches = ".+")
class PasswordSessionPostgresTest {
    @Test
    void bootstrapIsSingleUseAndSessionsHaveIndependentDeadlines(@TempDir Path folder) throws Exception {
        var source = new DriverManagerDataSource(System.getenv("RERAG_PG_URL"),
                System.getenv("RERAG_PG_USER"), System.getenv("RERAG_PG_PASSWORD"));
        var db = new JdbcTemplate(source);
        var manager = new DataSourceTransactionManager(source);
        var directory = mock(TenantDirectory.class);
        var access = new DirectoryPolicy.Access(true, Set.of(), Set.of(), Set.of(), Set.of(), null);
        when(directory.session("owner")).thenReturn(new TenantDirectory.Session(
                "demo", 1, "owner", true, true, access));
        var sessions = new BrowserSessions(db, directory);
        var seed = LocalTokens.generate();
        Path file = Files.writeString(folder.resolve("credentials"), "owner=" + seed);
        var accounts = new AccountService(db, directory, sessions, manager, Optional.empty(), file.toString());
        var password = LocalTokens.generate();
        var request = new MockHttpServletRequest();
        request.addHeader("X-Rerag-Browser", "1");

        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            // All objects are private to this connection. Never initialize a real administrator.
            tx.setRollbackOnly();
            db.execute("create temporary table iam_policy(revision bigint)");
            db.execute("set local search_path to pg_temp");
            assertTrue(db.queryForObject("select current_schema()::text", String.class).startsWith("pg_temp_"));
            db.execute("insert into iam_policy values (1)");
            db.execute("create temporary table iam_token(actor text)");
            LoginSchema.install(db);
            var setup = new AccountService.Proof("owner", password, seed);
            var recovery = accounts.setPassword(setup, null, request);
            assertNotNull(recovery.code());
            var failure = assertThrows(ResponseStatusException.class, () -> accounts.setPassword(
                    new AccountService.Proof("owner", LocalTokens.generate(), seed), null, request));
            assertEquals(401, failure.getStatusCode().value());

            var response = new MockHttpServletResponse();
            accounts.login(new AccountService.Proof("owner", password, null), request, response);
            var cookie = response.getHeader("Set-Cookie").split(";", 2)[0].split("=", 2);
            var browser = new MockHttpServletRequest();
            browser.addHeader("X-Rerag-Browser", "1");
            browser.setCookies(new Cookie(cookie[0], cookie[1]));
            var id = sessions.find(browser, false).orElseThrow().id();
            db.update("update iam_browser set seen=now()-interval '31 minutes' where id=?", id);
            assertTrue(sessions.find(browser, true).isEmpty());
            db.update("update iam_browser set seen=now(), expires=now()-interval '1 second' where id=?", id);
            assertTrue(sessions.find(browser, true).isEmpty());

            for (int i = 0; i < 6; i++) {
                sessions.create(request, new MockHttpServletResponse(), "owner", "PASSWORD", null);
            }
            assertEquals(5, db.queryForObject("select count(*) from iam_browser", Integer.class));
            assertEquals(0, db.queryForObject("select count(*) from iam_browser where id=?", Integer.class, id));
        });
    }
}
