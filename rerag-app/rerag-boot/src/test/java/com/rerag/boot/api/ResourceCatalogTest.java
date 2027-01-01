package com.rerag.boot.api;

import static org.junit.jupiter.api.Assertions.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.web.server.ResponseStatusException;

class ResourceCatalogTest {
    @TempDir Path dir;
    final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    final JdbcTemplate db = new JdbcTemplate(source);
    final DataSourceTransactionManager tx = new DataSourceTransactionManager(source);
    final ModelAdmission budget = new ModelAdmission(db,tx,new SimpleMeterRegistry(),"local",16,4,2,300,300000,2048);

    ResourceCatalog catalog() { return new ResourceCatalog(db,tx,dir,budget); }

    void mount(String id, String key, String group) throws Exception {
        Files.writeString(dir.resolve(id+".properties"), "group="+group+"\nmodel=m1\nkey="+key+
                "\nendpoint=https://chat.example.org/v1/chat/completions\n");
    }

    ResourceCatalog.Change item(String id, long rev, boolean enabled) {
        return new ResourceCatalog.Change(rev,id,1,1,40,200000,enabled,false);
    }

    @Test void versionedReloadAndDrain() throws Exception {
        var first = catalog();
        var second = catalog();
        mount("alice","old-secret","sales");
        first.save(item("alice",0,true),"admin");
        var resource = second.snapshot().resources().getFirst();
        assertFalse(second.snapshot().toString().contains("old-secret"));
        assertFalse(first.target(resource).toString().contains("old-secret"));
        mount("alice","new-secret","sales");
        assertEquals("new-secret",first.target(resource).key());
        assertThrows(ResponseStatusException.class,()->first.save(item("alice",0,false),"admin"));
        var removal = new ResourceCatalog.Change(1,"alice",0,0,0,0,false,true);
        assertThrows(ResponseStatusException.class,()->second.save(removal,"admin"));
        first.save(item("alice",1,false),"admin");
        second.save(new ResourceCatalog.Change(2,"alice",0,0,0,0,false,true),"admin");
        assertTrue(first.snapshot().resources().isEmpty());
        assertThrows(ResponseStatusException.class,()->first.vault.read("../secret"));
    }
}
