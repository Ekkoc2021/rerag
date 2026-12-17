package com.rerag.service.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class WikiPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void appliesDefaultsForOptionalSettings() {
        WikiProperties properties = new WikiProperties(
                "http://127.0.0.1:18080/", "secret-token", null, null, null,
                "retail", null, "GE", "shop", null, null, null, null, false);

        assertThat(properties.tokenHeader()).isEqualTo("Authorization");
        assertThat(properties.tokenPrefix()).isEqualTo("Bearer ");
        assertThat(properties.listPath())
                .isEqualTo("/api/pages?updatedSince={since}&includeDeleted=true");
        assertThat(properties.trustLevelDefault()).isEqualTo(TrustLevel.OFFICIAL);
        assertThat(properties.documentIdPrefix()).isEqualTo("wiki");
        assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.productCode()).isNull();
        assertThat(properties.failOnPageError()).isFalse();
    }

    @Test
    void bindsFromReragWikiProperties() {
        runner.withPropertyValues(
                        "rerag.wiki.base-url=http://127.0.0.1:18080/",
                        "rerag.wiki.token=top-secret",
                        "rerag.wiki.token-header=X-Wiki-Token",
                        "rerag.wiki.token-prefix=Token",
                        "rerag.wiki.list-path=/v2/pages?since={since}&deleted={includeDeleted}",
                        "rerag.wiki.knowledge-space=retail",
                        "rerag.wiki.product-code=A",
                        "rerag.wiki.region=GE",
                        "rerag.wiki.channel=shop",
                        "rerag.wiki.trust-level-default=EXPERIENCE",
                        "rerag.wiki.document-id-prefix=docs",
                        "rerag.wiki.connect-timeout=2s",
                        "rerag.wiki.read-timeout=7s",
                        "rerag.wiki.fail-on-page-error=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    WikiProperties properties = context.getBean(WikiProperties.class);
                    assertThat(properties.baseUrl()).isEqualTo("http://127.0.0.1:18080/");
                    assertThat(properties.token()).isEqualTo("top-secret");
                    assertThat(properties.tokenHeader()).isEqualTo("X-Wiki-Token");
                    assertThat(properties.tokenPrefix()).isEqualTo("Token");
                    assertThat(properties.listPath())
                            .isEqualTo("/v2/pages?since={since}&deleted={includeDeleted}");
                    assertThat(properties.knowledgeSpace()).isEqualTo("retail");
                    assertThat(properties.productCode()).isEqualTo("A");
                    assertThat(properties.region()).isEqualTo("GE");
                    assertThat(properties.channel()).isEqualTo("shop");
                    assertThat(properties.trustLevelDefault()).isEqualTo(TrustLevel.EXPERIENCE);
                    assertThat(properties.documentIdPrefix()).isEqualTo("docs");
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(7));
                    assertThat(properties.failOnPageError()).isTrue();
                });
    }

    @Test
    void bindingFailsWhenRequiredScopeIsMissing() {
        runner.withPropertyValues(
                        "rerag.wiki.base-url=http://127.0.0.1:18080/",
                        "rerag.wiki.token=top-secret",
                        "rerag.wiki.knowledge-space=retail",
                        "rerag.wiki.channel=shop")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void toStringRedactsToken() {
        WikiProperties properties = new WikiProperties(
                "http://127.0.0.1:18080/", "super-secret-token", null, null, null,
                "retail", "A", "GE", "shop", null, null, null, null, false);

        assertThat(properties.toString())
                .doesNotContain("super-secret-token")
                .contains("token=***");
    }

    @Test
    void trimsScopeAndOptionalProductCodeAndSupportsRawTokenPrefix() {
        WikiProperties properties = new WikiProperties(
                " http://127.0.0.1:18080/ ", " secret ", " X-Token ", "",
                " /api/pages?updatedSince={since}&includeDeleted={includeDeleted} ",
                " retail ", "   ", " GE ", " shop ", null, " docs ", null, null, true);

        assertThat(properties.baseUrl()).isEqualTo("http://127.0.0.1:18080/");
        assertThat(properties.token()).isEqualTo("secret");
        assertThat(properties.tokenHeader()).isEqualTo("X-Token");
        assertThat(properties.tokenPrefix()).isEmpty();
        assertThat(properties.knowledgeSpace()).isEqualTo("retail");
        assertThat(properties.productCode()).isNull();
        assertThat(properties.region()).isEqualTo("GE");
        assertThat(properties.channel()).isEqualTo("shop");
        assertThat(properties.documentIdPrefix()).isEqualTo("docs");
    }

    @Test
    void rejectsInvalidBaseUrl() {
        assertThatThrownBy(() -> withBaseUrl(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("base-url");
        assertThatThrownBy(() -> withBaseUrl(" "))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("base-url");
        assertThatThrownBy(() -> withBaseUrl("ftp://wiki.local"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("base-url");
        assertThatThrownBy(() -> withBaseUrl("/relative"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> withBaseUrl("http://user:pass@wiki.local"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("base-url");
        assertThatThrownBy(() -> withBaseUrl("http://wiki.local/?x=1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidTokenAndHeaderSettings() {
        assertThatThrownBy(() -> withToken(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("token");
        assertThatThrownBy(() -> withToken(" "))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("token");
        assertThatThrownBy(() -> withToken("bad\ntoken"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("token");
        assertThatThrownBy(() -> withToken("bad\rtoken"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("token");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", "Bad Header", null, null,
                "retail", null, "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tokenHeader");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, "Bearer\r\n", null,
                "retail", null, "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tokenPrefix");
    }

    @Test
    void rejectsInvalidScopeAndPrefix() {
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                null, null, "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("knowledgeSpace");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "bad space", null, "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("knowledgeSpace");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", null, " ", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("region");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", null, "GE", null, null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("channel");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", "bad\0product", "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("productCode");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", null, "GE", "shop", null, "bad prefix", null, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("documentIdPrefix");
    }

    @Test
    void rejectsInvalidListPath() {
        assertListPathRejected(" ");
        assertListPathRejected("api/pages?updatedSince={since}");
        assertListPathRejected("/api/pages?limit=1");
        assertListPathRejected("/api/pages?updatedSince={since}&x={unknown}");
        assertListPathRejected("/api/pages?updatedSince={since");
        assertListPathRejected("/api/pages?updatedSince={since}&x=}");
        assertListPathRejected("/api/pages with space?updatedSince={since}");
        assertListPathRejected("/api/pages?updatedSince={since}\r\nX: y");
    }

    @Test
    void rejectsNonPositiveTimeouts() {
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", null, "GE", "shop", null, null,
                Duration.ZERO, null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("connectTimeout");
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, null,
                "retail", null, "GE", "shop", null, null,
                null, Duration.ofSeconds(-1), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("readTimeout");
    }

    private static void assertListPathRejected(String listPath) {
        assertThatThrownBy(() -> new WikiProperties(
                "http://127.0.0.1:18080/", "secret", null, null, listPath,
                "retail", null, "GE", "shop", null, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("listPath");
    }

    private static WikiProperties withBaseUrl(String baseUrl) {
        return new WikiProperties(baseUrl, "secret", null, null, null,
                "retail", null, "GE", "shop", null, null, null, null, false);
    }

    private static WikiProperties withToken(String token) {
        return new WikiProperties("http://127.0.0.1:18080/", token, null, null, null,
                "retail", null, "GE", "shop", null, null, null, null, false);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(WikiProperties.class)
    static class PropertiesConfig {
    }
}
