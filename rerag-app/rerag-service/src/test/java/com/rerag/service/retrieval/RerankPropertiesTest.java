package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class RerankPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void bindsUrlModelApiKeyAndTimeoutsWithPositiveDefaults() {
        runner.withPropertyValues(
                        "rerag.rerank.url=http://127.0.0.1:9000/rerank",
                        "rerag.rerank.model=rerank-model",
                        "rerag.rerank.api-key=secret-key")
                .run(context -> {
                    RerankProperties properties = context.getBean(RerankProperties.class);
                    assertThat(properties.url()).isEqualTo("http://127.0.0.1:9000/rerank");
                    assertThat(properties.model()).isEqualTo("rerank-model");
                    assertThat(properties.apiKey()).isEqualTo("secret-key");
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(2));
                });
    }

    @Test
    void bindsExplicitTimeouts() {
        runner.withPropertyValues(
                        "rerag.rerank.url=https://gateway.local/rerank",
                        "rerag.rerank.model=m",
                        "rerag.rerank.connect-timeout=2s",
                        "rerag.rerank.request-timeout=10s")
                .run(context -> {
                    RerankProperties properties = context.getBean(RerankProperties.class);
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(10));
                    assertThat(properties.apiKey()).isNull();
                });
    }

    @Test
    void rejectsInvalidValues() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties(null, "m", null, null, null))
                .withMessageContaining("url must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties(" ", "m", null, null, null))
                .withMessageContaining("url must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("ftp://host/rerank", "m", null, null, null))
                .withMessageContaining("http(s)");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", " ", null, null, null))
                .withMessageContaining("model must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", "m", " ", null, null))
                .withMessageContaining("api-key must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", "m", null, Duration.ZERO, null))
                .withMessageContaining("connect-timeout must be positive");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", "m", null, null,
                        Duration.ofMillis(-1)))
                .withMessageContaining("request-timeout must be positive");
    }

    @Test
    void rejectsControlCharactersWithoutLeakingSecrets() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", "m", "key-S3CR3T\nvalue",
                        null, null))
                .withMessageContaining("control characters")
                .satisfies(failure -> {
                    assertThat(failure.getMessage()).doesNotContain("S3CR3T");
                    assertThat(failure.getMessage()).doesNotContain("value");
                });
        assertThatIllegalArgumentException().isThrownBy(() ->
                new RerankProperties("http://host/rerank", "model-S3CR3T\r",
                        null, null, null))
                .withMessageContaining("control characters")
                .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("S3CR3T"));
    }

    @Test
    void toStringRedactsApiKey() {
        RerankProperties properties = new RerankProperties("http://host/rerank", "m",
                "super-secret-key", null, null);
        assertThat(properties.toString())
                .doesNotContain("super-secret-key")
                .contains("***")
                .contains("model=m")
                .contains("http://host/rerank");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RerankProperties.class)
    static class PropertiesConfig {
    }
}
