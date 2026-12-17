package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class ElasticsearchPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void bindsUrlDefaultsIndexAndTimeouts() {
        runner.withPropertyValues("rerag.elasticsearch.url=http://127.0.0.1:9200")
                .run(context -> {
                    ElasticsearchProperties properties =
                            context.getBean(ElasticsearchProperties.class);
                    assertThat(properties.url()).isEqualTo("http://127.0.0.1:9200");
                    assertThat(properties.index()).isEqualTo("rerag-evidence");
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(properties.username()).isNull();
                    assertThat(properties.password()).isNull();
                    assertThat(properties.apiKey()).isNull();
                    assertThat(properties.hybridEnabled()).isFalse();
                    assertThat(properties.embeddingDimensions()).isEqualTo(1024);
                    assertThat(properties.candidateLimit()).isEqualTo(50);
                    assertThat(properties.numCandidates()).isEqualTo(100);
                    assertThat(properties.rrfK()).isEqualTo(60);
                    assertThat(properties.rerankLimit()).isNull();
                });
    }

    @Test
    void bindsHybridSettingsAndValidatesRanges() {
        runner.withPropertyValues(
                        "rerag.elasticsearch.url=http://127.0.0.1:9200",
                        "rerag.elasticsearch.hybrid-enabled=true",
                        "rerag.elasticsearch.embedding-dimensions=768",
                        "rerag.elasticsearch.candidate-limit=20",
                        "rerag.elasticsearch.num-candidates=40",
                        "rerag.elasticsearch.rrf-k=30",
                        "rerag.elasticsearch.rerank-limit=10")
                .run(context -> {
                    ElasticsearchProperties properties =
                            context.getBean(ElasticsearchProperties.class);
                    assertThat(properties.hybridEnabled()).isTrue();
                    assertThat(properties.embeddingDimensions()).isEqualTo(768);
                    assertThat(properties.candidateLimit()).isEqualTo(20);
                    assertThat(properties.numCandidates()).isEqualTo(40);
                    assertThat(properties.rrfK()).isEqualTo(30);
                    assertThat(properties.rerankLimit()).isEqualTo(10);
                });
        assertThatIllegalArgumentException().isThrownBy(() -> hybridProperties(0, 50, 100, 60, null))
                .withMessageContaining("embedding-dimensions must be positive");
        assertThatIllegalArgumentException().isThrownBy(() -> hybridProperties(1024, 0, 100, 60, null))
                .withMessageContaining("candidate-limit must be positive");
        assertThatIllegalArgumentException().isThrownBy(() -> hybridProperties(1024, 50, 0, 60, null))
                .withMessageContaining("num-candidates must be positive");
        assertThatIllegalArgumentException().isThrownBy(() -> hybridProperties(1024, 50, 100, 0, null))
                .withMessageContaining("rrf-k must be positive");
        assertThatIllegalArgumentException().isThrownBy(() -> hybridProperties(1024, 50, 100, 60, 0))
                .withMessageContaining("rerank-limit must be positive");
    }

    @Test
    void hybridModeRequiresNumCandidatesAtLeastCandidateLimit() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> hybridProperties(1024, 100, 99, 60, null))
                .withMessageContaining("num-candidates")
                .withMessageContaining("candidate-limit");
        assertThat(hybridProperties(1024, 100, 100, 60, null).numCandidates()).isEqualTo(100);
        assertThat(hybridProperties(1024, 100, 200, 60, null).candidateLimit()).isEqualTo(100);
        ElasticsearchProperties disabled = new ElasticsearchProperties(
                "http://127.0.0.1:9200", null, null, null, null, null, null,
                false, 1024, 100, 99, 60, null);
        assertThat(disabled.hybridEnabled()).isFalse();
    }

    private static ElasticsearchProperties hybridProperties(int dims, int candidates,
                                                             int numCandidates, int rrfK,
                                                             Integer rerankLimit) {
        return new ElasticsearchProperties("http://127.0.0.1:9200", null, null, null, null,
                null, null, true, dims, candidates, numCandidates, rrfK, rerankLimit);
    }

    @Test
    void bindsExplicitIndexAuthAndTimeouts() {
        runner.withPropertyValues(
                        "rerag.elasticsearch.url=http://es.local:9200",
                        "rerag.elasticsearch.index=custom-evidence",
                        "rerag.elasticsearch.username=alice",
                        "rerag.elasticsearch.password=secret",
                        "rerag.elasticsearch.connect-timeout=2s",
                        "rerag.elasticsearch.request-timeout=10s")
                .run(context -> {
                    ElasticsearchProperties properties =
                            context.getBean(ElasticsearchProperties.class);
                    assertThat(properties.index()).isEqualTo("custom-evidence");
                    assertThat(properties.username()).isEqualTo("alice");
                    assertThat(properties.password()).isEqualTo("secret");
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(10));
                });
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties(" ", null, null, null, null, null, null))
                .withMessageContaining("rerag.elasticsearch.url must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties("http://127.0.0.1:9200", null, "alice", null,
                        null, null, null))
                .withMessageContaining("must be set together");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties("http://127.0.0.1:9200", null, "alice", "secret",
                        "api-key", null, null))
                .withMessageContaining("not both");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties("http://127.0.0.1:9200", null, null, null,
                        " ", null, null))
                .withMessageContaining("api-key must not be blank");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties("http://127.0.0.1:9200", null, null, null, null,
                        Duration.ZERO, null))
                .withMessageContaining("connect-timeout must be positive");
        assertThatIllegalArgumentException().isThrownBy(() ->
                new ElasticsearchProperties("http://127.0.0.1:9200", null, null, null, null,
                        null, Duration.ofSeconds(-1)))
                .withMessageContaining("request-timeout must be positive");
    }

    @Test
    void validatesIndexNameByElasticsearchRules() {
        assertThat(propertiesWithIndex("rerag-evidence").index()).isEqualTo("rerag-evidence");
        assertThat(propertiesWithIndex("a.b_c-9").index()).isEqualTo("a.b_c-9");
        assertThat(propertiesWithIndex("a".repeat(255)).index()).hasSize(255);

        for (String invalid : new String[]{"", " ", "Rerag", "-leading", "_leading", "+leading",
                ".", "..", "has space", "has/slash", "has:colon", "has+plus", "a".repeat(256)}) {
            assertThatIllegalArgumentException()
                    .as("index name '%s'", invalid)
                    .isThrownBy(() -> propertiesWithIndex(invalid))
                    .withMessageContaining("rerag.elasticsearch.index is not a valid");
        }
    }

    @Test
    void toStringRedactsApiKeyAndPassword() {
        var apiKeyProperties = new ElasticsearchProperties("http://127.0.0.1:9200", null, null,
                null, "super-secret-api-key", null, null);
        assertThat(apiKeyProperties.toString())
                .doesNotContain("super-secret-api-key")
                .contains("***");

        var passwordProperties = new ElasticsearchProperties("http://127.0.0.1:9200", null,
                "alice", "super-secret-password", null, null, null);
        assertThat(passwordProperties.toString())
                .doesNotContain("super-secret-password")
                .contains("***");
    }

    @Test
    void rejectsControlCharactersInHeaderValuesWithoutLeakingSecrets() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ElasticsearchProperties("http://127.0.0.1:9200", null,
                        null, null, "api-S3CR3T\nvalue", null, null))
                .withMessageContaining("control characters")
                .satisfies(failure -> {
                    assertThat(failure.getMessage()).doesNotContain("S3CR3T");
                    assertThat(failure.getMessage()).doesNotContain("value");
                });
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ElasticsearchProperties("http://127.0.0.1:9200", null,
                        "user", "pass-S3CR3T\rvalue", null, null, null))
                .withMessageContaining("control characters")
                .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("S3CR3T"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ElasticsearchProperties("http://127.0.0.1:9200", null,
                        "user-S3CR3T\u0000", "pass", null, null, null))
                .withMessageContaining("control characters")
                .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("S3CR3T"));
    }

    private static ElasticsearchProperties propertiesWithIndex(String index) {
        return new ElasticsearchProperties("http://127.0.0.1:9200", index, null, null, null,
                null, null);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ElasticsearchProperties.class)
    static class PropertiesConfig {
    }
}
