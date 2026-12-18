package com.rerag.service.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.config.IngestionWiringAutoConfiguration;
import com.rerag.service.config.LocalReasoningConfig;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class TicketConfigTest {

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        IngestionWiringAutoConfiguration.class))
                .withUserConfiguration(TicketConfig.class, LocalReasoningConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .withBean(JdbcTemplate.class, TicketConfigTest::h2JdbcTemplate);
    }

    private ApplicationContextRunner configuredRunner(String sourceProperty) {
        return runner().withPropertyValues(commonProperties(sourceProperty));
    }

    private static ChatClient stubChatClient() {
        return ChatClient.builder(new StubChatModel("{}").model()).build();
    }

    @Test
    void registersNoTicketBeansWhenSourceIsNotConfigured() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(TicketProperties.class);
            assertThat(context).doesNotHaveBean(TicketSource.class);
            assertThat(context).doesNotHaveBean(QaExtractor.class);
            assertThat(context).doesNotHaveBean(TicketImportService.class);
        });
    }

    @Test
    void chatClientRegistersLlmExtractorAndImportServiceWhenTableIsConfigured() {
        configuredRunner("rerag.tickets.table=tickets")
                .withBean(ChatClient.class, TicketConfigTest::stubChatClient)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TicketProperties.class);
                    assertThat(context).hasSingleBean(TicketSource.class);
                    assertThat(context.getBean(TicketSource.class))
                            .isInstanceOf(JdbcTicketSource.class);
                    assertThat(context).hasSingleBean(QaExtractor.class);
                    assertThat(context.getBean(QaExtractor.class))
                            .isInstanceOf(LlmQaExtractor.class);
                    assertThat(context).hasSingleBean(IngestService.class);
                    assertThat(context).hasSingleBean(TicketImportService.class);
                });
    }

    @Test
    void withoutChatClientCustomExtractorStillCreatesImportService() {
        QaExtractor custom = ticket -> Optional.of(new ExtractedQa("Q", "C", "S", 0.9));
        configuredRunner("rerag.tickets.table=tickets")
                .withBean(QaExtractor.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(QaExtractor.class);
                    assertThat(context.getBean(QaExtractor.class)).isSameAs(custom)
                            .isNotInstanceOf(LlmQaExtractor.class);
                    assertThat(context).hasSingleBean(TicketSource.class);
                    assertThat(context).hasSingleBean(TicketImportService.class);
                });
    }

    @Test
    void withoutChatClientOrCustomExtractorContextStartsWithoutImportService() {
        configuredRunner("rerag.tickets.table=tickets").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TicketSource.class);
            assertThat(context).doesNotHaveBean(QaExtractor.class);
            assertThat(context).doesNotHaveBean(TicketImportService.class);
        });
    }

    @Test
    void activatesWithSelectSqlInsteadOfTable() {
        runner().withBean(ChatClient.class, TicketConfigTest::stubChatClient)
                .withPropertyValues("rerag.tickets.source-id=helpdesk",
                        "rerag.tickets.select-sql=SELECT * FROM tickets",
                        "rerag.tickets.id-column=id",
                        "rerag.tickets.question-column=description",
                        "rerag.tickets.resolution-column=resolution",
                        "rerag.tickets.knowledge-space=retail",
                        "rerag.tickets.dimensions.product=A",
                        "rerag.tickets.dimensions.region=GE",
                        "rerag.tickets.dimensions.channel=shop")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TicketSource.class);
                    assertThat(context).hasSingleBean(TicketImportService.class);
                });
    }

    @Test
    void invalidTicketConfigurationFailsStartup() {
        runner().withPropertyValues("rerag.tickets.source-id=helpdesk",
                        "rerag.tickets.table=tickets")
                .run(context -> assertThat(context).hasFailed());
    }

    private static String[] commonProperties(String sourceProperty) {
        return new String[] {
                "rerag.tickets.source-id=helpdesk",
                sourceProperty,
                "rerag.tickets.id-column=id",
                "rerag.tickets.question-column=description",
                "rerag.tickets.resolution-column=resolution",
                "rerag.tickets.knowledge-space=retail",
                "rerag.tickets.dimensions.product=A",
                "rerag.tickets.dimensions.region=GE",
                "rerag.tickets.dimensions.channel=shop"
        };
    }

    private static JdbcTemplate h2JdbcTemplate() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:ticket_config_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
                "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        return new JdbcTemplate(dataSource);
    }
}
