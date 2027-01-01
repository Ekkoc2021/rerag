package com.rerag.boot.api;

import com.sun.net.httpserver.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** A private test trust store and real loopback TLS. No production key, DNS lookup or paid call. */
class ResourceWireTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger requests = new AtomicInteger();

    @Test void ordinaryAndStreamingUseSameBudgetAndRotatedCredentials() throws Exception {
        var tls = testContext();
        var remote = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        remote.setHttpsConfigurator(new HttpsConfigurator(tls));
        remote.createContext("/v1/chat/completions",this::handle);
        remote.start();
        int port = remote.getAddress().getPort();
        try (var http = HttpClient.newBuilder().sslContext(tls).build()) {
            var source = new DriverManagerDataSource(
                    "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
            var db = new JdbcTemplate(source);
            var tx = new DataSourceTransactionManager(source);
            var meters = new SimpleMeterRegistry();
            var budget = new ModelAdmission(db,tx,meters,"test",4,2,1,50,500000,100);
            var catalog = new ResourceCatalog(db,tx,directory,budget);
            var router = new ResourceRouter(catalog,budget,db,mapper,"m1",ResourceRouter.Policy.ROUND_ROBIN);
            var api = new ResourcesApi(Optional.of(catalog),Optional.of(router));
            mount("a","invalid-test",port);
            mount("b","working-test",port);
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(api).build();
            var first = new ResourceCatalog.Change(0,"a",1,2,100,100000,true,false);
            var body = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/api/v1/governance/resources").header("X-User-Id","admin")
                    .contentType("application/json").content(mapper.writeValueAsBytes(first)))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(body.contains("m1"));
            assertFalse(body.contains("invalid-test"));
            api.update("admin",new ResourceCatalog.Change(1,"b",1,2,100,100000,true,false));
            var stream = new StreamingChat("https://127.0.0.1:1","unused","m1",mapper);
            stream.router = router;
            ReflectionTestUtils.setField(stream,"admission",budget);
            ReflectionTestUtils.setField(stream,"http",http);
            ReflectionTestUtils.setField(router,"http",http);
            var original = mock(ChatModel.class);
            var controlled = new ModelControl.Controlled(original,db,meters,"",null,budget,3);
            controlled.router = router;
            db.execute("create table chat_usage(model text,fallback boolean,ok boolean,ms bigint,input int,output int)");
            var prompt = new Prompt("光猫红灯怎么处理",ChatOptions.builder().model("m1").maxTokens(50).build());
            assertEquals("ordinary",controlled.call(prompt).getResult().getOutput().getText());
            assertEquals("AUTH",api.list().health().get("a"));
            mount("b","rotated-test",port);
            try (var turn = new LiveTurn(LiveTurn.Mode.FAST,"operator",stream,mapper,new ByteArrayOutputStream())) {
                var answer = controlled.call(prompt,new ModelControl.Observer() {
                    public void invoked(String model,Integer in,Integer out) {}
                    public LiveTurn generation() { return turn; }
                });
                assertEquals("stream",answer.getResult().getOutput().getText());
                assertEquals(1,turn.stats().attempts().size());
                assertTrue(turn.stats().routed());
            }
            assertEquals(3,requests.get());
            assertEquals(0,api.list().loads().get("group").active());
            assertEquals(3,api.list().loads().get("group").requests());
            assertEquals(2,api.list().reports().get("b").calls());
            assertFalse(mapper.writeValueAsString(api.list()).contains("rotated-test"));
            mount("b","working-test",port);
            api.update("admin",new ResourceCatalog.Change(2,"b",1,2,100,100000,false,false));
            assertEquals("OFF",api.probe(new ResourcesApi.ProbeRequest("b")).health().get("b"));
            assertEquals(4,requests.get());
            assertThrows(ModelAdmission.Denied.class,()-> controlled.call(prompt));
            assertEquals(4,requests.get());
            verify(original,never()).call(any(Prompt.class));
        } finally {
            remote.stop(0);
        }
    }

    private void mount(String id,String secret,int port) throws Exception {
        Files.writeString(directory.resolve(id+".properties"),"group=group\nmodel=m1\nkey="+secret+
                "\nendpoint=https://127.0.0.1:"+port+"/v1/chat/completions\n");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            var body = mapper.readTree(exchange.getRequestBody().readAllBytes());
            boolean streaming = body.path("stream").asBoolean(false);
            String expected = streaming ? "Bearer rotated-test" : "Bearer working-test";
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401,-1);
                return;
            }
            String payload = streaming ? """
                data: {"id":"chat-123456","model":"m1","choices":[{"delta":{"content":"stream"},"finish_reason":"stop"}],"usage":{"prompt_tokens":15,"completion_tokens":2}}

                data: [DONE]

                """ : """
                {"model":"m1","choices":[{"message":{"content":"ordinary"},"finish_reason":"stop"}],"usage":{"prompt_tokens":13,"completion_tokens":2}}
                """;
            byte[] bytes = payload.getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type",streaming ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private SSLContext testContext() throws Exception {
        String tool = File.separatorChar=='\\' ? "keytool.exe" : "keytool";
        Path file = directory.resolve("loopback.p12");
        String password = UUID.randomUUID().toString();
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",tool).toString(),
                "-genkeypair","-alias","loopback","-keystore",file.toString(),"-storepass",password,
                "-storetype","PKCS12","-keyalg","EC","-dname","CN=localhost","-ext","SAN=ip:127.0.0.1","-validity","1")
                .redirectErrorStream(true).start();
        String diagnostic = new String(keytool.getInputStream().readAllBytes(),UTF_8);
        assertEquals(0,keytool.waitFor(),diagnostic);
        var store = KeyStore.getInstance(file.toFile(),password.toCharArray());
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store,password.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(),trust.getTrustManagers(),null);
        return tls;
    }
}
