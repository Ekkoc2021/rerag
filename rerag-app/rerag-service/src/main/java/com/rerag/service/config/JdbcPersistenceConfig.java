package com.rerag.service.config;

import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.persistence.JdbcConversationStore;
import com.rerag.service.persistence.JdbcDocumentCatalog;
import com.rerag.service.persistence.JdbcDocumentVersionStore;
import com.rerag.service.persistence.JdbcSchemaInitializer;
import com.rerag.service.persistence.JdbcTraceStore;
import com.rerag.service.persistence.mapper.AnswerTraceMapper;
import com.rerag.service.persistence.mapper.ConversationMapper;
import com.rerag.service.persistence.mapper.ConversationMessageMapper;
import com.rerag.service.persistence.mapper.ConversationSummaryMapper;
import com.rerag.service.persistence.mapper.DocumentCatalogMapper;
import com.rerag.service.persistence.mapper.DocumentVersionChunkMapper;
import com.rerag.service.persistence.mapper.DocumentVersionMapper;
import java.util.Objects;
import javax.sql.DataSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Registers the PostgreSQL-backed persistence adapters when {@code rerag.persistence.mode}
 * normalizes to {@code jdbc} (trimmed, case-insensitive). The schema at
 * {@code db/schema-postgresql.sql} is initialized idempotently before the adapters are used. Every
 * bean is conditional on a missing bean of the same type, so a deployment can replace any adapter
 * (or the {@link JdbcTemplate}) while keeping the rest.
 *
 * <p>MyBatis-Plus mapper scanning is attached to this conditionally registered configuration, so it
 * is active only in JDBC mode and does not register mappers in memory mode. The adapters receive
 * the {@link PlatformTransactionManager} so update-then-insert upserts can run their insert inside
 * a nested transaction (JDBC savepoint) and survive PostgreSQL statement failure semantics. Trace
 * retention is configured with {@code rerag.persistence.trace-max-rows}, defaulting to
 * {@value JdbcTraceStore#DEFAULT_MAX_ROWS}.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(JdbcPersistenceCondition.class)
@MapperScan("com.rerag.service.persistence.mapper")
public class JdbcPersistenceConfig {

    @Bean
    @ConditionalOnMissingBean(JdbcTemplate.class)
    public JdbcTemplate reragJdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
    }

    @Bean
    @ConditionalOnMissingBean(JdbcSchemaInitializer.class)
    public JdbcSchemaInitializer jdbcSchemaInitializer(DataSource dataSource) {
        return new JdbcSchemaInitializer(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean(DocumentVersionStore.class)
    public DocumentVersionStore documentVersionStore(
            DocumentVersionMapper versionMapper,
            DocumentVersionChunkMapper chunkMapper,
            JdbcSchemaInitializer schemaInitializer,
            PlatformTransactionManager transactionManager) {
        Objects.requireNonNull(schemaInitializer, "schemaInitializer");
        return new JdbcDocumentVersionStore(versionMapper, chunkMapper, transactionManager);
    }

    @Bean
    @ConditionalOnMissingBean(DocumentCatalog.class)
    public DocumentCatalog documentCatalog(DocumentCatalogMapper catalogMapper,
                                           JdbcSchemaInitializer schemaInitializer,
                                           PlatformTransactionManager transactionManager) {
        Objects.requireNonNull(schemaInitializer, "schemaInitializer");
        return new JdbcDocumentCatalog(catalogMapper, transactionManager);
    }

    @Bean
    @ConditionalOnMissingBean(ConversationStore.class)
    public ConversationStore conversationStore(ConversationMapper conversationMapper,
                                               ConversationMessageMapper messageMapper,
                                               ConversationSummaryMapper summaryMapper,
                                               JdbcSchemaInitializer schemaInitializer,
                                               PlatformTransactionManager transactionManager) {
        Objects.requireNonNull(schemaInitializer, "schemaInitializer");
        return new JdbcConversationStore(conversationMapper, messageMapper, summaryMapper,
                transactionManager);
    }

    @Bean
    @ConditionalOnMissingBean(TraceStore.class)
    public TraceStore traceStore(AnswerTraceMapper traceMapper,
                                 JdbcSchemaInitializer schemaInitializer,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${rerag.persistence.trace-max-rows:"
                                         + JdbcTraceStore.DEFAULT_MAX_ROWS + "}")
                                 int traceMaxRows) {
        Objects.requireNonNull(schemaInitializer, "schemaInitializer");
        return new JdbcTraceStore(traceMapper, traceMaxRows, transactionManager);
    }
}
