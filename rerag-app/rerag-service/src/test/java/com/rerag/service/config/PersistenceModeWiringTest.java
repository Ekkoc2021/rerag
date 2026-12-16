package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.InMemoryDocumentCatalog;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.observ.InMemoryTraceStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.persistence.JdbcDocumentCatalog;
import com.rerag.service.persistence.JdbcDocumentVersionStore;
import com.rerag.service.persistence.JdbcPersistenceTestConfig;
import com.rerag.service.persistence.JdbcTraceStore;
import com.rerag.service.persistence.mapper.AnswerTraceMapper;
import com.rerag.service.persistence.mapper.DocumentCatalogMapper;
import com.rerag.service.persistence.mapper.DocumentVersionChunkMapper;
import com.rerag.service.persistence.mapper.DocumentVersionMapper;
import java.util.List;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PersistenceModeWiringTest {

    private final ApplicationContextRunner memoryRunner = new ApplicationContextRunner()
            .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
            .withPropertyValues("rerag.retrieval.mode=memory");

    @Test
    void defaultMemoryModeUsesOnlyInMemoryStores() {
        memoryRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertSingleStoreBeans(context);
            assertThat(context.getBean(DocumentVersionStore.class))
                    .isInstanceOf(InMemoryDocumentVersionStore.class);
            assertThat(context.getBean(DocumentCatalog.class))
                    .isInstanceOf(InMemoryDocumentCatalog.class);
            assertThat(context.getBean(TraceStore.class))
                    .isInstanceOf(InMemoryTraceStore.class);
            assertMemoryModeHasNoMappers(context);
        });
    }

    @Test
    void mybatisPlusAutoConfigurationBacksOffWithoutADataSourceInMemoryMode() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(MybatisPlusAutoConfiguration.class))
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertSingleStoreBeans(context);
                    assertMemoryModeHasNoMappers(context);
                    assertThat(context).doesNotHaveBean(SqlSessionFactory.class);
                });
    }

    @Test
    void explicitMemoryModeUsesOnlyInMemoryStores() {
        memoryRunner.withPropertyValues("rerag.persistence.mode=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertSingleStoreBeans(context);
                    assertThat(context.getBean(DocumentVersionStore.class))
                            .isInstanceOf(InMemoryDocumentVersionStore.class);
                    assertThat(context.getBean(DocumentCatalog.class))
                            .isInstanceOf(InMemoryDocumentCatalog.class);
                    assertThat(context.getBean(TraceStore.class))
                            .isInstanceOf(InMemoryTraceStore.class);
                    assertMemoryModeHasNoMappers(context);
                });
    }

    @Test
    void jdbcModeUsesOnlyJdbcStoresEvenWhenMemoryRetrievalIsEnabled() {
        new ApplicationContextRunner()
                .withUserConfiguration(LocalReasoningConfig.class, RetrievalConsistencyConfig.class,
                        JdbcPersistenceTestConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory",
                        "rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertSingleStoreBeans(context);
                    assertJdbcBean(context, DocumentVersionStore.class,
                            JdbcDocumentVersionStore.class);
                    assertJdbcBean(context, DocumentCatalog.class, JdbcDocumentCatalog.class);
                    assertJdbcBean(context, TraceStore.class, JdbcTraceStore.class);
                });
    }

    @Test
    void jdbcModeIsNormalizedForWhitespaceAndCase() {
        for (String mode : List.of(" jdbc ", "JDBC", " JdBC ")) {
            new ApplicationContextRunner()
                    .withUserConfiguration(LocalReasoningConfig.class,
                            RetrievalConsistencyConfig.class, JdbcPersistenceTestConfig.class)
                    .withPropertyValues("rerag.retrieval.mode=memory",
                            "rerag.persistence.mode=" + mode)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertSingleStoreBeans(context);
                        assertJdbcBean(context, DocumentVersionStore.class,
                                JdbcDocumentVersionStore.class);
                        assertJdbcBean(context, DocumentCatalog.class,
                                JdbcDocumentCatalog.class);
                        assertJdbcBean(context, TraceStore.class, JdbcTraceStore.class);
                    });
        }
    }

    @Test
    void explicitMemoryModeIsNormalizedForWhitespaceAndCase() {
        memoryRunner.withPropertyValues("rerag.persistence.mode= MEMORY ")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertSingleStoreBeans(context);
                    assertThat(context.getBean(DocumentVersionStore.class))
                            .isInstanceOf(InMemoryDocumentVersionStore.class);
                    assertThat(context.getBean(DocumentCatalog.class))
                            .isInstanceOf(InMemoryDocumentCatalog.class);
                    assertThat(context.getBean(TraceStore.class))
                            .isInstanceOf(InMemoryTraceStore.class);
                });
    }

    private static void assertSingleStoreBeans(org.springframework.boot.test.context.assertj.AssertableApplicationContext context) {
        assertThat(context).hasSingleBean(DocumentVersionStore.class);
        assertThat(context).hasSingleBean(DocumentCatalog.class);
        assertThat(context).hasSingleBean(TraceStore.class);
        assertThat(context.getBeansOfType(DocumentVersionStore.class)).hasSize(1);
        assertThat(context.getBeansOfType(DocumentCatalog.class)).hasSize(1);
        assertThat(context.getBeansOfType(TraceStore.class)).hasSize(1);
    }

    private static void assertMemoryModeHasNoMappers(
            org.springframework.boot.test.context.assertj.AssertableApplicationContext context) {
        assertThat(context).doesNotHaveBean(DocumentVersionMapper.class);
        assertThat(context).doesNotHaveBean(DocumentVersionChunkMapper.class);
        assertThat(context).doesNotHaveBean(DocumentCatalogMapper.class);
        assertThat(context).doesNotHaveBean(AnswerTraceMapper.class);
    }

    private static <T> void assertJdbcBean(
            org.springframework.boot.test.context.assertj.AssertableApplicationContext context,
            Class<T> portType, Class<?> jdbcType) {
        T bean = context.getBean(portType);
        assertThat(AopUtils.isAopProxy(bean)).isTrue();
        assertThat(AopUtils.getTargetClass(bean)).isEqualTo(jdbcType);
    }
}
