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

    ResourceRouter router(ResourceCatalog catalog) {
        return new ResourceRouter(catalog,budget,db,new tools.jackson.databind.ObjectMapper(),"m1",ResourceRouter.Policy.ADAPTIVE);
    }

    @Test void oneGroupOneSlotAcrossNodesAndIndependentOverflow() throws Exception {
        var a = catalog();
        var b = catalog();
        for (String name : java.util.List.of("alice","bob","carol")) {
            mount(name,"test-secret",name.equals("carol") ? "ops" : "care");
            a.save(item(name,a.snapshot().revision(),true),"admin");
        }
        var primary = a.snapshot().resources().getFirst();
        try (var held = budget.reserve(primary,3,ModelAdmission.Lane.ONLINE,500)) {
            var node = router(b);
            assertEquals(1,node.loads().get("care").active());
            node.execute("m1", ModelAdmission.Lane.ONLINE,500,(target,slot) -> {
                assertEquals("carol",target.id());
                assertThrows(ModelAdmission.Denied.class, () -> router(a).execute("m1",
                        ModelAdmission.Lane.ONLINE,1,(t,s) -> fail("overbooked")));
                return new org.springframework.ai.chat.model.ChatResponse(java.util.List.of());
            });
        }
        assertEquals(0,router(a).loads().get("care").active());
        assertThrows(ModelAdmission.Denied.class, () -> budget.reserve(primary,2,ModelAdmission.Lane.ONLINE,1));
    }

    @Test void limitPausesGroupButBadKeyOnlyIsolatesOneAlias() throws Exception {
        var c = catalog();
        for (String id : java.util.List.of("a","b","c")) {
            mount(id,"test-secret",id.equals("c") ? "ops" : "sales");
            c.save(item(id,c.snapshot().revision(),true),"admin");
        }
        var calls = new java.util.ArrayList<String>();
        var headers = java.net.http.HttpHeaders.of(java.util.Map.of(),(k,v)->true);
        var first = router(c);
        first.execute("m1",ModelAdmission.Lane.ONLINE,100,(target,slot)->{
            calls.add(target.id());
            if (calls.size()==1) throw new ResourceHealth.Rejection(429,headers);
            return new org.springframework.ai.chat.model.ChatResponse(java.util.List.of());
        });
        assertEquals(java.util.List.of("a","c"),calls);
        assertEquals(429,router(c).health.paused().get("g:sales"));
        db.update("delete from model_cooldown");
        var health = first.health;
        health.reject(c.snapshot().resources().getFirst(),new ResourceHealth.Rejection(401,headers));
        assertEquals(java.util.Map.of("k:a",401),router(c).health.paused());
        assertFalse(new ResourceHealth.Rejection(400,headers).retryable());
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
