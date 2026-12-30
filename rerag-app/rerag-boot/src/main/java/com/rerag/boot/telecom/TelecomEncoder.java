package com.rerag.boot.telecom;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** The configured internal endpoint is the only allowed destination. Never follow redirects with credentials. */
final class TelecomEncoder {
    record Batch(String model, List<List<double[]>> vectors) {}
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json;
    private final URI endpoint;
    private final String key;

    TelecomEncoder(ObjectMapper json, String base, String key) {
        this.json = json;
        this.endpoint = URI.create(base).resolve("/v1/encode");
        this.key = key;
        if (!key.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Telecom key required");
    }

    Batch encode(List<List<String>> pages) {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("pages", pages)))).build();
        try {
            var reply = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (reply.statusCode() != 200 || reply.body().length > 2_000_000) throw new Unavailable();
            var batch = json.readValue(reply.body(), Batch.class);
            if (batch.model() == null || batch.vectors().size() != pages.size()) throw new Unavailable();
            for (int i = 0; i < pages.size(); i++) {
                var vectors = batch.vectors().get(i);
                if (vectors.size() != pages.get(i).size()) throw new Unavailable();
                for (var v : vectors) {
                    double norm = OperatorIndex.dot(v, v);
                    if (!Double.isFinite(norm) || Math.abs(norm - 1) > .001) throw new Unavailable();
                }
            }
            return batch;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        } catch (java.io.IOException | RuntimeException e) {
            throw new Unavailable();
        }
    }

    static final class Unavailable extends RuntimeException {}
}
