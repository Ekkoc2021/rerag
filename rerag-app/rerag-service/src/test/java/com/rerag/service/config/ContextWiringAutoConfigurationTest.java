package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.rerag.service.context.CharBasedTokenEstimator;
import com.rerag.service.context.ContextAssembler;
import com.rerag.service.context.ContextCompressor;
import com.rerag.service.context.ContextManager;
import com.rerag.service.context.ContextProperties;
import com.rerag.service.context.ContextRenderer;
import com.rerag.service.context.ContextRetriever;
import com.rerag.service.context.ContextProvider;
import com.rerag.service.context.DbConversationRetriever;
import com.rerag.service.context.ExternalContextHttpClient;
import com.rerag.service.context.ExternalContextProvider;
import com.rerag.service.context.HybridContextProvider;
import com.rerag.service.context.LlmQueryRewriter;
import com.rerag.service.context.LlmSummaryCompressor;
import com.rerag.service.context.LocalContextProvider;
import com.rerag.service.context.PassthroughQueryRewriter;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.RemoteContextCompressor;
import com.rerag.service.context.SlidingWindowCompressor;
import com.rerag.service.context.ThirdPartyMemoryRetriever;
import com.rerag.service.context.TokenEstimator;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.InMemoryConversationStore;
import com.rerag.service.persistence.JdbcConversationStore;
import com.rerag.service.persistence.JdbcPersistenceTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class ContextWiringAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ContextWiringAutoConfiguration.class));

    @Test
    void defaultsWireLocalInMemoryContextWithoutChatClient() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TokenEstimator.class);
            assertThat(context.getBean(TokenEstimator.class))
                    .isInstanceOf(CharBasedTokenEstimator.class);
            assertThat(context).hasSingleBean(ContextAssembler.class);
            assertThat(context).hasSingleBean(ContextRenderer.class);
            assertThat(context).hasSingleBean(ConversationStore.class);
            assertThat(context.getBean(ConversationStore.class))
                    .isInstanceOf(InMemoryConversationStore.class);
            assertThat(context).hasSingleBean(ContextRetriever.class);
            assertThat(context.getBean(ContextRetriever.class))
                    .isInstanceOf(DbConversationRetriever.class);
            assertThat(context).hasSingleBean(ContextCompressor.class);
            assertThat(context.getBean(ContextCompressor.class))
                    .isInstanceOf(SlidingWindowCompressor.class);
            assertThat(context).hasSingleBean(QueryRewriter.class);
            assertThat(context.getBean(QueryRewriter.class))
                    .isInstanceOf(PassthroughQueryRewriter.class);
            assertThat(context).hasSingleBean(ContextManager.class);
            assertThat(context).hasSingleBean(com.rerag.service.context.ContextProvider.class);
            assertThat(context.getBean(com.rerag.service.context.ContextProvider.class))
                    .isInstanceOf(com.rerag.service.context.LocalContextProvider.class);
            assertThat(context).doesNotHaveBean(
                    com.rerag.service.context.ExternalContextHttpClient.class);
            assertThat(context.getBean(ContextProperties.class).recentWindowMessages())
                    .isEqualTo(6);
            assertThat(context.getBean(ContextProperties.class).exposeRewrittenQuestion())
                    .isTrue();
            assertThat(context.getBean(ContextProperties.class).compressor())
                    .isEqualTo("local");
            assertThat(context.getBean(ContextProperties.class).retriever())
                    .isEqualTo("auto");
        });
    }

    @Test
    void bindsContextProperties() {
        runner.withPropertyValues("rerag.context.recent-window-messages=2",
                        "rerag.context.recall-enabled=false",
                        "rerag.context.mode=hybrid",
                        "rerag.context.expose-rewritten-question=false",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ContextProperties properties = context.getBean(ContextProperties.class);
                    assertThat(properties.recentWindowMessages()).isEqualTo(2);
                    assertThat(properties.recallEnabled()).isFalse();
                    assertThat(properties.mode()).isEqualTo("hybrid");
                    assertThat(properties.exposeRewrittenQuestion()).isFalse();
                    assertThat(properties.external().baseUrl())
                            .isEqualTo("http://127.0.0.1:9");
                });
    }

    @Test
    void withChatClientUsesLlmRewriterAndSummaryCompressor() {
        runner.withUserConfiguration(ChatClientConfig.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(QueryRewriter.class))
                    .isInstanceOf(LlmQueryRewriter.class);
            assertThat(context.getBean(ContextCompressor.class))
                    .isInstanceOf(LlmSummaryCompressor.class);
        });
    }

    @Test
    void disablingRewriteFallsBackToPassthroughEvenWithChatClient() {
        runner.withUserConfiguration(ChatClientConfig.class)
                .withPropertyValues("rerag.context.rewrite-enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(QueryRewriter.class))
                            .isInstanceOf(PassthroughQueryRewriter.class);
                });
    }

    @Test
    void customBeansWinOverDefaults() {
        QueryRewriter customRewriter = (question, context) ->
                new com.rerag.service.context.RewrittenQuery(question, "custom", false);
        TokenEstimator customEstimator = text -> 1;
        runner.withBean(QueryRewriter.class, () -> customRewriter)
                .withBean(TokenEstimator.class, () -> customEstimator)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(QueryRewriter.class)).isSameAs(customRewriter);
                    assertThat(context.getBean(TokenEstimator.class)).isSameAs(customEstimator);
                });
    }

    @Test
    void jdbcPersistenceModeUsesJdbcConversationStore() {
        runner.withUserConfiguration(JdbcPersistenceTestConfig.class)
                .withPropertyValues("rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ConversationStore.class);
                    assertThat(context.getBean(ConversationStore.class))
                            .isInstanceOf(JdbcConversationStore.class);
                    assertThat(context).hasSingleBean(ContextManager.class);
                });
    }

    @Test
    void externalModeWiresExternalProviderThirdPartyRetrieverAndHttpClient() {
        runner.withPropertyValues("rerag.context.mode=external",
                        "rerag.context.external.base-url=http://127.0.0.1:9",
                        "rerag.context.external.api-key=secret")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ContextProvider.class);
                    assertThat(context.getBean(ContextProvider.class))
                            .isInstanceOf(ExternalContextProvider.class);
                    assertThat(context).hasSingleBean(ExternalContextHttpClient.class);
                    assertThat(context).hasSingleBean(ContextRetriever.class);
                    assertThat(context.getBean(ContextRetriever.class))
                            .isInstanceOf(ThirdPartyMemoryRetriever.class);
                    assertThat(context).hasSingleBean(ConversationStore.class);
                    assertThat(context.getBean(ConversationStore.class))
                            .isInstanceOf(InMemoryConversationStore.class);
                    assertThat(context.getBean(ExternalContextHttpClient.class).toString())
                            .doesNotContain("secret");
                });
    }

    @Test
    void hybridModeWiresHybridProviderThirdPartyRetrieverAndHttpClient() {
        runner.withPropertyValues("rerag.context.mode=hybrid",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ContextProvider.class);
                    assertThat(context.getBean(ContextProvider.class))
                            .isInstanceOf(HybridContextProvider.class);
                    assertThat(context).hasSingleBean(ExternalContextHttpClient.class);
                    assertThat(context.getBean(ContextRetriever.class))
                            .isInstanceOf(ThirdPartyMemoryRetriever.class);
                    assertThat(context).hasSingleBean(ContextManager.class);
                });
    }

    @Test
    void nonLocalModeWithoutBaseUrlFailsStartupWithClearMessage() {
        for (String mode : new String[]{"external", "hybrid"}) {
            runner.withPropertyValues("rerag.context.mode=" + mode)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure())
                                .hasMessageContaining("rerag.context.external.base-url")
                                .hasMessageContaining(mode);
                    });
        }
    }

    @Test
    void remoteCompressorUsesHttpWhenConfigured() {
        runner.withPropertyValues("rerag.context.compressor=remote",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ContextCompressor.class);
                    assertThat(context.getBean(ContextCompressor.class))
                            .isInstanceOf(RemoteContextCompressor.class);
                    assertThat(context.getBean(ContextProvider.class))
                            .isInstanceOf(LocalContextProvider.class);
                });
    }

    @Test
    void autoCompressorUsesRemoteWhenBaseUrlIsPresentAndLocalOtherwise() {
        runner.withPropertyValues("rerag.context.compressor=auto",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ContextCompressor.class))
                            .isInstanceOf(RemoteContextCompressor.class);
                });
        runner.withPropertyValues("rerag.context.compressor=auto").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ContextCompressor.class))
                    .isInstanceOf(SlidingWindowCompressor.class);
        });
    }

    @Test
    void remoteCompressorWithoutBaseUrlFailsStartupWithClearMessage() {
        runner.withPropertyValues("rerag.context.compressor=remote")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasMessageContaining("rerag.context.external.base-url")
                            .hasMessageContaining("compressor");
                });
    }

    @Test
    void retrieverPropertyCanForceLocalRetrieverInHybridMode() {
        runner.withPropertyValues("rerag.context.mode=hybrid",
                        "rerag.context.retriever=local",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ContextRetriever.class))
                            .isInstanceOf(DbConversationRetriever.class);
                    assertThat(context.getBean(ContextProvider.class))
                            .isInstanceOf(HybridContextProvider.class);
                });
    }

    @Test
    void thirdPartyRetrieverWithoutBaseUrlFailsStartupWithClearMessage() {
        runner.withPropertyValues("rerag.context.retriever=third-party")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasMessageContaining("rerag.context.external.base-url")
                            .hasMessageContaining("retriever");
                });
    }

    @Test
    void customContextProviderBeanWinsOverModeDefaults() {
        ContextProvider custom = new ContextProvider() {
            @Override
            public com.rerag.service.context.ContextProviderResult load(
                    com.rerag.service.context.LoadContextRequest request) {
                throw new UnsupportedOperationException("not used");
            }

            @Override
            public com.rerag.service.conversation.AppendTurnResult appendTurn(
                    com.rerag.service.context.TurnRecord record) {
                throw new UnsupportedOperationException("not used");
            }

            @Override
            public java.util.Optional<com.rerag.service.conversation.ConversationSummary>
                    compact(com.rerag.service.context.CompactRequest request) {
                return java.util.Optional.empty();
            }
        };
        runner.withBean(ContextProvider.class, () -> custom)
                .withPropertyValues("rerag.context.mode=hybrid",
                        "rerag.context.external.base-url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ContextProvider.class)).isSameAs(custom);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class ChatClientConfig {

        @Bean
        ChatClient chatClient() {
            return mock(ChatClient.class);
        }
    }
}
