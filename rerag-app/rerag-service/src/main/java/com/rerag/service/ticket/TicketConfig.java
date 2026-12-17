package com.rerag.service.ticket;

import com.rerag.service.ingest.IngestService;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Optional auto-configuration for the historical ticket connector. It activates only when a base
 * {@code rerag.tickets.*} source property is present, binds and validates {@link TicketProperties},
 * and creates the default {@link JdbcTicketSource} unless the application provides its own bean.
 *
 * <p>The default LLM-backed {@link QaExtractor} is registered only when a {@link ChatClient} bean
 * exists and no custom {@link QaExtractor} is supplied. {@link TicketImportService} is registered
 * only when some {@link QaExtractor} exists (LLM-backed or user-provided); if neither is present
 * the context still starts and only the source/properties beans are created, so an application
 * without a model can run other features without an unsatisfied dependency failure. This
 * configuration is ordered after {@link com.rerag.service.reasoning.ChatClientConfig} so the
 * ChatClient definition is visible regardless of component-scan order. No scheduler, cursor
 * persistence or catalog integration is registered here.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(TicketSourceConfiguredCondition.class)
@EnableConfigurationProperties(TicketProperties.class)
@Order(Ordered.LOWEST_PRECEDENCE)
public class TicketConfig {

    @Bean
    @ConditionalOnMissingBean
    public TicketSource ticketSource(TicketProperties properties,
                                     ObjectProvider<JdbcTemplate> jdbcTemplate,
                                     ObjectProvider<DataSource> dataSource) {
        JdbcTemplate template = jdbcTemplate.getIfAvailable();
        if (template == null) {
            DataSource available = dataSource.getIfAvailable();
            if (available == null) {
                throw new IllegalStateException(
                        "Ticket source requires a JdbcTemplate or DataSource bean");
            }
            template = new JdbcTemplate(available);
        }
        return new JdbcTicketSource(template, properties);
    }

    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnMissingBean(QaExtractor.class)
    public QaExtractor llmQaExtractor(ChatClient chatClient) {
        return new LlmQaExtractor(Objects.requireNonNull(chatClient, "chatClient"));
    }

    @Bean
    @ConditionalOnBean(QaExtractor.class)
    @ConditionalOnMissingBean
    public TicketImportService ticketImportService(TicketSource source, QaExtractor extractor,
                                                   IngestService ingestService,
                                                   TicketProperties properties) {
        return new TicketImportService(source, extractor, ingestService, properties);
    }
}
