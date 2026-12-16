package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ParserClientConfigTest {

    @Test
    void registersHttpParserClientFromConfiguredProperties() {
        new ApplicationContextRunner()
                .withUserConfiguration(ParserClientConfig.class)
                .withPropertyValues(
                        "rerag.parser.base-url=http://parser.local:8081",
                        "rerag.parser.token=synthetic-test-token")
                .run(context -> {
                    assertThat(context).hasSingleBean(ParserClient.class);
                    assertThat(context).hasSingleBean(ParserProperties.class);
                    assertThat(context.getBean(ParserClient.class)).isInstanceOf(HttpParserClient.class);
                    assertThat(context.getBean(ParserProperties.class).baseUrl())
                            .isEqualTo("http://parser.local:8081");
                    assertThat(context.getBean(ParserProperties.class).token())
                            .isEqualTo("synthetic-test-token");
                    assertThat(context.getBean(ParserProperties.class).connectTimeout())
                            .isEqualTo(Duration.ofSeconds(5));
                    assertThat(context.getBean(ParserProperties.class).readTimeout())
                            .isEqualTo(Duration.ofSeconds(30));
                });
    }

    @Test
    void customParserClientIsNotReplaced() {
        ParserClient custom = (documentId, filename, content) -> List.of();

        new ApplicationContextRunner()
                .withUserConfiguration(ParserClientConfig.class)
                .withPropertyValues(
                        "rerag.parser.base-url=http://parser.local:8081",
                        "rerag.parser.token=synthetic-test-token")
                .withBean(ParserClient.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasSingleBean(ParserClient.class);
                    assertThat(context.getBean(ParserClient.class)).isSameAs(custom);
                });
    }

    @Test
    void doesNotRegisterClientWhenParserPropertiesAreAbsent() {
        new ApplicationContextRunner()
                .withUserConfiguration(ParserClientConfig.class)
                .run(context -> assertThat(context).doesNotHaveBean(ParserClient.class));
    }
}
