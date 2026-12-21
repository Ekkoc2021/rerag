package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ContextPropertiesTest {

    @Test
    void noArgConstructorUsesDocumentedDefaults() {
        ContextProperties properties = ContextProperties.defaults();

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.mode()).isEqualTo("local");
        assertThat(properties.recentWindowMessages()).isEqualTo(6);
        assertThat(properties.recentWindowTokens()).isEqualTo(1200);
        assertThat(properties.summaryTriggerTokens()).isEqualTo(1500);
        assertThat(properties.summaryMaxTokens()).isEqualTo(400);
        assertThat(properties.totalMaxTokens()).isEqualTo(2000);
        assertThat(properties.recallEnabled()).isTrue();
        assertThat(properties.recallTopK()).isEqualTo(3);
        assertThat(properties.recallMaxTokens()).isEqualTo(300);
        assertThat(properties.rewriteEnabled()).isTrue();
        assertThat(properties.cacheDegradedResults()).isFalse();
        assertThat(properties.external().baseUrl()).isEmpty();
        assertThat(properties.external().apiKey()).isEmpty();
        assertThat(properties.external().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.external().requestTimeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void normalizesModeAndRejectsUnknownValues() {
        ContextProperties hybrid = new ContextProperties(true, " HYBRID ", null, null, null,
                null, null, null, null, null, null, null, null);
        assertThat(hybrid.mode()).isEqualTo("hybrid");

        assertThatThrownBy(() -> new ContextProperties(true, "remote", null, null, null, null,
                null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mode");
    }

    @Test
    void rejectsNegativeBudgetsAndNonPositiveTimeouts() {
        assertThatThrownBy(() -> new ContextProperties(true, null, -1, null, null, null, null,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recent-window-messages");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, 0, null, null,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("summary-trigger-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null, null,
                null, 0, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recall-top-k");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null, null,
                null, null, null, null, null,
                new ContextProperties.External("", "", Duration.ZERO, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("connect-timeout");
    }

    @Test
    void rejectsNonPositiveBudgetsAndBudgetsAboveTotal() {
        assertThatThrownBy(() -> new ContextProperties(true, null, 0, null, null, null, null,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recent-window-messages");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, 0, null, null, null,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recent-window-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, 0, null,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("summary-max-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null, 0,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("total-max-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null, null,
                null, null, 0, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recall-max-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, 1200, null, 400, 1000,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recent-window-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, 100, null, 500, 400,
                null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("summary-max-tokens");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, 100, null, 400, 400,
                null, null, 500, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recall-max-tokens");
    }

    @Test
    void exposesRewrittenQuestionByDefaultAndCanBeDisabled() {
        assertThat(ContextProperties.defaults().exposeRewrittenQuestion()).isTrue();
        ContextProperties hidden = new ContextProperties(true, null, null, null, null, null,
                null, null, null, null, null, null, null, false);
        assertThat(hidden.exposeRewrittenQuestion()).isFalse();
        ContextProperties explicit = new ContextProperties(true, null, null, null, null, null,
                null, null, null, null, null, null, null, true);
        assertThat(explicit.exposeRewrittenQuestion()).isTrue();
    }

    @Test
    void defaultsCompressorAndRetrieverKeepLocalBehavior() {
        ContextProperties properties = ContextProperties.defaults();

        assertThat(properties.compressor()).isEqualTo("local");
        assertThat(properties.retriever()).isEqualTo("auto");
    }

    @Test
    void normalizesCompressorAndRetrieverValuesAndRejectsUnknownOnes() {
        ContextProperties configured = new ContextProperties(true, null, null, null, null,
                null, null, null, null, null, null, null, null, null, " REMOTE ",
                " THIRD-PARTY ");
        assertThat(configured.compressor()).isEqualTo("remote");
        assertThat(configured.retriever()).isEqualTo("third-party");

        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null,
                null, null, null, null, null, null, null, null, "cloud", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("compressor");
        assertThatThrownBy(() -> new ContextProperties(true, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, "external"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("retriever");
    }

    @Test
    void externalPropertiesRedactApiKeyInToString() {
        ContextProperties.External external = new ContextProperties.External(
                "http://127.0.0.1:9", "top-secret-key", Duration.ofSeconds(1),
                Duration.ofSeconds(2));

        assertThat(external.toString()).doesNotContain("top-secret-key");
    }
}
