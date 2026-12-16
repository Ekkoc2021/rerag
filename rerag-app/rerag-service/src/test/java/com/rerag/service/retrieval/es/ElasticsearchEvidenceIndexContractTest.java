package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceBackendContract;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.UpsertOutcome;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Live Elasticsearch run of the shared backend contract. Destructive scope is limited to a fresh,
 * uniquely named index prefixed {@code rerag-evidence-it-} created for each test and deleted after.
 * The adapter does not tune refresh; the test wrapper calls refresh after writes so the contract's
 * immediate read-after-write checks are deterministic.
 */
@Tag("elasticsearch")
@EnabledIfEnvironmentVariable(named = "RERAG_ES_URL", matches = "(?s).*\\S.*")
class ElasticsearchEvidenceIndexContractTest extends EvidenceBackendContract {

    private static final String IT_PREFIX = "rerag-evidence-it-";

    private final HttpClient rawClient = HttpClient.newHttpClient();
    private String baseUrl;
    private String indexName;
    private String authorization;
    private ElasticsearchEvidenceIndex index;

    @BeforeEach
    void setUp() {
        baseUrl = trimTrailingSlashes(System.getenv("RERAG_ES_URL"));
        indexName = IT_PREFIX + UUID.randomUUID().toString().toLowerCase(Locale.ROOT);
        String username = envOrNull("RERAG_ES_USERNAME");
        String password = envOrNull("RERAG_ES_PASSWORD");
        String apiKey = envOrNull("RERAG_ES_API_KEY");
        var properties = new ElasticsearchProperties(baseUrl, indexName, username, password,
                apiKey, null, null);
        authorization = authorization(properties);
        index = new ElasticsearchEvidenceIndex(properties);
        index.ensureIndex();
    }

    @AfterEach
    void tearDown() {
        if (baseUrl == null || indexName == null || !indexName.startsWith(IT_PREFIX)) {
            return;
        }
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(
                    URI.create(baseUrl + "/" + encode(indexName))).DELETE();
            if (authorization != null) {
                builder.header("Authorization", authorization);
            }
            rawClient.send(builder.build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // Best-effort cleanup of the dedicated test index only.
        }
    }

    @Override
    protected EvidenceRetriever reader() {
        return index;
    }

    @Override
    protected ChunkIndexWriter writer() {
        return new RefreshingWriter(index);
    }

    private void refresh() {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(
                    URI.create(baseUrl + "/" + encode(indexName) + "/_refresh")).POST(
                    HttpRequest.BodyPublishers.noBody());
            if (authorization != null) {
                builder.header("Authorization", authorization);
            }
            HttpResponse<String> response =
                    rawClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("refresh failed with HTTP " + response.statusCode());
            }
        } catch (Exception failure) {
            throw new IllegalStateException("refresh failed", failure);
        }
    }

    private final class RefreshingWriter implements ChunkIndexWriter {
        private final ChunkIndexWriter delegate;

        private RefreshingWriter(ChunkIndexWriter delegate) {
            this.delegate = delegate;
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            UpsertOutcome outcome = delegate.upsert(chunk);
            refresh();
            return outcome;
        }

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            delegate.publishVersion(chunks);
            refresh();
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            delegate.withdraw(chunkId, documentVersion);
            refresh();
        }
    }

    private static String authorization(ElasticsearchProperties properties) {
        if (properties.apiKey() != null) {
            return "ApiKey " + properties.apiKey();
        }
        if (properties.username() != null) {
            String token = Base64.getEncoder().encodeToString(
                    (properties.username() + ":" + properties.password())
                            .getBytes(StandardCharsets.UTF_8));
            return "Basic " + token;
        }
        return null;
    }

    private static String envOrNull(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String trimTrailingSlashes(String value) {
        String trimmed = value.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
