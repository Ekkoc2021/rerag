package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExternalContextHttpClientTest {

    private static final String API_KEY = "super-secret-api-key";

    private FakeContextHttpServer server;

    @BeforeEach
    void setUp() throws Exception {
        server = FakeContextHttpServer.start();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void rejectsBlankInvalidOrCredentialBearingBaseUrlsWithoutEchoingSecrets() {
        assertThatThrownBy(() -> new ExternalContextHttpClient(" ", API_KEY,
                Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url")
                .hasMessageNotContaining(API_KEY);
        assertThatThrownBy(() -> new ExternalContextHttpClient("not a url", API_KEY,
                Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url")
                .hasMessageNotContaining(API_KEY);
        assertThatThrownBy(() -> new ExternalContextHttpClient(
                "ftp://example.test", API_KEY, Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url");
        assertThatThrownBy(() -> new ExternalContextHttpClient(
                "http://user:pass@example.test", API_KEY, Duration.ofSeconds(1),
                Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url")
                .hasMessageNotContaining("pass");
    }

    @Test
    void rejectsBaseUrlsWithQueryOrFragment() {
        assertThatThrownBy(() -> new ExternalContextHttpClient(
                "http://example.test?token=secret", API_KEY, Duration.ofSeconds(1),
                Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url")
                .hasMessageNotContaining("secret");
        assertThatThrownBy(() -> new ExternalContextHttpClient(
                "http://example.test/path#fragment", API_KEY, Duration.ofSeconds(1),
                Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url")
                .hasMessageNotContaining("example.test");
    }

    @Test
    void rejectsApiKeysContainingAnyControlCharacter() {
        for (String key : new String[]{"bad\u0000key", "bad\nkey", "bad\rkey",
                "bad\tkey", "bad\u0001key", "bad\u007fkey"}) {
            assertThatThrownBy(() -> new ExternalContextHttpClient(server.url(), key,
                    Duration.ofSeconds(1), Duration.ofSeconds(1)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("api-key")
                    .hasMessageNotContaining(key);
        }
    }

    @Test
    void oversizedResponseBodyIsRejectedAsInvalidResponse() {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(1), Duration.ofSeconds(1));
        ObjectNode body = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        server.respond("/context/load", 200,
                "{\"pad\":\"" + "a".repeat(ExternalContextHttpClient.MAX_RESPONSE_CHARS) + "\"}");

        assertThatThrownBy(() -> client.post("/context/load", body))
                .isInstanceOf(ExternalContextException.class)
                .hasMessageContaining("too large")
                .satisfies(error -> {
                    ExternalContextException failure = (ExternalContextException) error;
                    assertThat(failure.retryable()).isFalse();
                    assertThat(failure.httpStatus()).isNull();
                });
    }

    @Test
    void redactsApiKeyFromToStringAndConfigurationToString() {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(1), Duration.ofSeconds(1));
        ContextProperties.External external = new ContextProperties.External(server.url(),
                API_KEY, Duration.ofSeconds(1), Duration.ofSeconds(1));

        assertThat(client.toString()).doesNotContain(API_KEY);
        assertThat(external.toString()).doesNotContain(API_KEY);
    }

    @Test
    void classifiesHttpStatusAndNeverEchoesApiKeyOrResponseBody() {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(1), Duration.ofSeconds(1));
        ObjectNode body = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        body.put("conversationId", "c1");

        server.respond("/context/load", 400, "{\"echo\":\"" + API_KEY + "\"}");
        assertThatThrownBy(() -> client.post("/context/load", body))
                .isInstanceOf(ExternalContextException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageNotContaining(API_KEY)
                .satisfies(error -> {
                    ExternalContextException failure = (ExternalContextException) error;
                    assertThat(failure.httpStatus()).isEqualTo(400);
                    assertThat(failure.retryable()).isFalse();
                    assertThat(failure.isUnsupportedEndpoint()).isFalse();
                });

        for (int status : new int[]{429, 500, 503}) {
            server.respond("/context/load", status, "{\"echo\":\"" + API_KEY + "\"}");
            assertThatThrownBy(() -> client.post("/context/load", body))
                    .isInstanceOf(ExternalContextException.class)
                    .hasMessageNotContaining(API_KEY)
                    .satisfies(error -> {
                        ExternalContextException failure = (ExternalContextException) error;
                        assertThat(failure.httpStatus()).isEqualTo(status);
                        assertThat(failure.retryable()).isTrue();
                    });
        }

        server.respond("/context/load", 404, "{}");
        assertThatThrownBy(() -> client.post("/context/load", body))
                .isInstanceOf(ExternalContextException.class)
                .satisfies(error -> assertThat(
                        ((ExternalContextException) error).isUnsupportedEndpoint()).isTrue());
    }

    @Test
    void malformedJsonAndTimeoutAreTypedFailures() {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(2), Duration.ofSeconds(5));
        ObjectNode body = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();

        server.respond("/context/load", 200, "not-json");
        assertThatThrownBy(() -> client.post("/context/load", body))
                .isInstanceOf(ExternalContextException.class)
                .hasMessageNotContaining(API_KEY)
                .satisfies(error -> assertThat(
                        ((ExternalContextException) error).retryable()).isFalse());

        server.on("/context/load", request ->
                FakeContextHttpServer.Response.delayed(200, "{}", 1_000));
        ExternalContextHttpClient timeoutClient = new ExternalContextHttpClient(server.url(),
                API_KEY, Duration.ofMillis(200), Duration.ofMillis(150));
        assertThatThrownBy(() -> timeoutClient.post("/context/load", body))
                .isInstanceOf(ExternalContextException.class)
                .hasMessageNotContaining(API_KEY)
                .satisfies(error -> assertThat(
                        ((ExternalContextException) error).retryable()).isTrue());
    }
}
