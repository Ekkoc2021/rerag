package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;

class LiveSocketTest {
    @Test void realContainerSupportsSwitchFromFlushedHeartbeatToNonBlockingTail()
            throws Exception {
        Path dir = Files.createDirectories(Path.of("target", "live-socket-test").toAbsolutePath());
        String previousHome = System.getProperty("catalina.home");
        String previousBase = System.getProperty("catalina.base");
        var server = new Tomcat();
        server.setBaseDir(dir.toString());
        server.setPort(0);
        var connector = server.getConnector();
        connector.setProperty("address", "127.0.0.1");
        var app = server.addContext("", dir.toString());
        var slots = new Semaphore(1);
        String prefix = "id: 1\nevent: ping\ndata: {}\n\n";
        String answer = "宽带🌊".repeat(4000);
        Tomcat.addServlet(app, "delivery", new HttpServlet() {
            @Override protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
                if (!slots.tryAcquire()) throw new IllegalStateException("Slot leaked");
                var delivery = new LiveDelivery(slots);
                try {
                    res.setContentType("text/event-stream;charset=UTF-8");
                    res.getOutputStream().write(prefix.getBytes(StandardCharsets.UTF_8));
                    res.flushBuffer();
                    delivery.send(req, res, answer.getBytes(StandardCharsets.UTF_8));
                } finally {
                    delivery.releaseIfSynchronous();
                }
            }
        }).setAsyncSupported(true);
        app.addServletMappingDecoded("/", "delivery");
        try (var http = HttpClient.newHttpClient()) {
            server.start();
            var uri = URI.create("http://127.0.0.1:" + connector.getLocalPort());
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build();
            for (int n = 0; n < 2; n++) {
                var received = http.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(received.statusCode()).isEqualTo(200);
                assertThat(received.body()).isEqualTo(prefix + answer);
            }
        } finally {
            server.stop();
            server.destroy();
            restore("catalina.home", previousHome);
            restore("catalina.base", previousBase);
        }
        assertThat(slots.availablePermits()).isOne();
    }

    private static void restore(String key, String old) {
        if (old == null) System.clearProperty(key);
        else System.setProperty(key, old);
    }
}
