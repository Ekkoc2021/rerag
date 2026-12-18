package com.rerag.service.wiki;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.config.IngestionWiringAutoConfiguration;
import com.rerag.service.config.LocalReasoningConfig;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParserClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class WikiConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    IngestionWiringAutoConfiguration.class))
            .withUserConfiguration(WikiConfig.class, LocalReasoningConfig.class,
                    ParserClientConfig.class);

    @Test
    void registersNoWikiBeansWhenBaseUrlIsAbsent() {
        runner.withPropertyValues(
                        "rerag.retrieval.mode=memory",
                        "rerag.parser.base-url=http://127.0.0.1:1",
                        "rerag.parser.token=parser-token")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(WikiProperties.class);
                    assertThat(context).doesNotHaveBean(WikiSource.class);
                    assertThat(context).doesNotHaveBean(WikiSyncService.class);
                });
    }

    @Test
    void createsWikiSourceAndSyncServiceInMemoryModeWithoutNetworkCalls() {
        runner.withPropertyValues(
                        "rerag.retrieval.mode=memory",
                        "rerag.parser.base-url=http://127.0.0.1:1",
                        "rerag.parser.token=parser-token",
                        "rerag.wiki.base-url=http://127.0.0.1:1",
                        "rerag.wiki.token=wiki-token",
                        "rerag.wiki.knowledge-space=retail",
                        "rerag.wiki.dimensions.product=A",
                        "rerag.wiki.dimensions.region=GE",
                        "rerag.wiki.dimensions.channel=shop")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(WikiProperties.class);
                    assertThat(context).hasSingleBean(ParserClient.class);
                    assertThat(context).hasSingleBean(IngestService.class);
                    assertThat(context).hasSingleBean(DocumentVersionStore.class);
                    assertThat(context).hasSingleBean(WikiSource.class);
                    assertThat(context).hasSingleBean(WikiSyncService.class);
                    assertThat(context.getBean(WikiSource.class))
                            .isInstanceOf(HttpWikiSource.class);
                });
    }
}
