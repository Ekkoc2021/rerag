package com.rerag.service.retrieval;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Static, operator-approved seeds with per-node cooldown and one shared deadline.
 * Only callers that know the operation is safe may opt into a single retry.
 * Neither redirects nor server-advertised addresses may receive our credentials.
 */
public final class StorageHttp implements AutoCloseable {
    private static final long COOLDOWN = TimeUnit.SECONDS.toNanos(5);
    private final List<String> nodes;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicLongArray failedAt;
    private final HttpClient client;
    private final String authorization;

    public StorageHttp(String seeds, Duration connectTimeout, String authorization) {
        this.nodes = endpoints(seeds);
        this.failedAt = new AtomicLongArray(nodes.size());
        this.authorization = authorization;
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    }

    public static List<String> endpoints(String seeds) {
        var nodes = Arrays.stream(seeds.split(",", -1)).map(String::strip)
                .map(value -> value.replaceFirst("/+$", "")).distinct().toList();
        if (nodes.isEmpty() || nodes.size() > 16) throw new IllegalArgumentException("Invalid storage node count");
        String scheme = null;
        for (String node : nodes) {
            URI uri;
            try {
                uri = URI.create(node);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Invalid storage endpoint");
            }
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || (scheme != null && !scheme.equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalArgumentException("Expected same-scheme HTTP(S) storage nodes without embedded secrets");
            }
            scheme = uri.getScheme();
        }
        return nodes;
    }

    public HttpResponse<String> send(String method, String path, String body, String type,
                                     Duration timeout, boolean replayable)
            throws IOException, InterruptedException {
        if (!path.startsWith("/") || path.startsWith("//"))
            throw new IllegalArgumentException("Storage API path must be relative to a configured endpoint");
        long start = System.nanoTime();
        int first = Math.floorMod(next.getAndIncrement(), nodes.size());
        int limit = replayable && nodes.size() > 1 ? 2 : 1;
        int previous = -1;
        for (int attempt = 0; attempt < limit; attempt++) {
            int index = select(first, previous);
            long remaining = timeout.toNanos() - (System.nanoTime() - start);
            if (remaining <= 0) throw new HttpTimeoutException("Storage deadline reached");
            long budget = Math.max(1, remaining / (limit - attempt));
            var request = HttpRequest.newBuilder(URI.create(nodes.get(index) + path))
                    .timeout(Duration.ofNanos(budget)).header("Accept", "application/json");
            if (authorization != null) request.header("Authorization", authorization);
            if (body != null) request.header("Content-Type", type);
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            try {
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                if (status != 502 && status != 503 && status != 504) return response;
                failedAt.set(index, System.nanoTime());
                if (attempt + 1 == limit) return response;
            } catch (IOException failure) {
                failedAt.set(index, System.nanoTime());
                if (attempt + 1 == limit) throw failure;
            }
            previous = index;
            first = (index + 1) % nodes.size();
        }
        throw new IllegalStateException("Missing storage attempt");
    }

    private int select(int first, int skip) {
        long now = System.nanoTime();
        for (int offset = 0; offset < nodes.size(); offset++) {
            int candidate = (first + offset) % nodes.size();
            if (candidate == skip) continue;
            long failed = failedAt.get(candidate);
            if (failed == 0 || now - failed >= COOLDOWN) return candidate;
        }
        // Every alternative is cooling down. Allow one probe, without an unbounded retry loop.
        return first;
    }

    @Override public void close() { client.close(); }
}
