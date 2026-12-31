package com.rerag.boot.telecom;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import static com.rerag.boot.telecom.OperatorIndex.Scene;

/** One bounded read per authorized ticket. Neither caller nor LLM can choose a destination or SQL. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.dispatch")
class DispatchClient {
    record Snapshot(Boolean available, String reference, Scene scene, String state, Long revision, Long observedAt) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Semaphore slots = new Semaphore(4);
    private final ObjectMapper json;
    private final URI destination;
    private final String credential;

    DispatchClient(ObjectMapper json, @Value("${rerag.telecom.dispatch}") String base,
                   @Value("${lab.dispatch.key}") String key) {
        if (!key.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Dispatch key required");
        this.json = json;
        destination = URI.create(base).resolve("/v1/status");
        credential = "Bearer " + key;
    }

    Snapshot lookup(Scene scene, String reference) {
        if (!slots.tryAcquire()) return null;
        try {
            var request = HttpRequest.newBuilder(destination).timeout(Duration.ofMillis(1200))
                    .header("Authorization",credential).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(
                            json.writeValueAsBytes(Map.of("scene",scene,"reference",reference)))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode()!=200 || response.body().length>4096) return null;
            return json.readValue(response.body(), Snapshot.class);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException ex) {
            return null;
        } finally {
            slots.release();
        }
    }
}
