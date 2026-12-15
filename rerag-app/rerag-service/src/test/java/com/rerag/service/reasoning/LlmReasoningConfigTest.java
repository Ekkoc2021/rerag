package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LlmReasoningConfigTest {

    @Test
    void registersBothAdaptersOnlyWhenAChatClientExists() {
        new ApplicationContextRunner()
                .withUserConfiguration(LlmReasoningConfig.class)
                .withBean(ChatClient.class, () -> mock(ChatClient.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(QueryPlanner.class);
                    assertThat(context).hasSingleBean(EvidenceAssessor.class);
                    assertThat(context).hasSingleBean(AnswerGenerator.class);
                    assertThat(context.getBean(QueryPlanner.class)).isInstanceOf(LlmQueryPlanner.class);
                    assertThat(context.getBean(EvidenceAssessor.class)).isInstanceOf(LlmEvidenceAssessor.class);
                    assertThat(context.getBean(AnswerGenerator.class))
                            .isInstanceOf(LlmAnswerGenerator.class);
                });
    }

    @Test
    void adapterWiringDoesNotDependOnScanOrder() {
        // User configurations are supplied in reverse order on purpose: ordering must come from
        // the configuration classes themselves, not from how Spring happens to discover them.
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ToolCallingAutoConfiguration.class, ChatClientAutoConfiguration.class))
                .withBean(ChatModel.class, () -> mock(ChatModel.class))
                .withUserConfiguration(LlmReasoningConfig.class, ChatClientConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ChatClient.class);
                    assertThat(context).hasSingleBean(QueryPlanner.class);
                    assertThat(context).hasSingleBean(EvidenceAssessor.class);
                    assertThat(context).hasSingleBean(AnswerGenerator.class);
                });
    }

    @Test
    void doesNotRegisterAdaptersWithoutAChatClient() {
        new ApplicationContextRunner()
                .withUserConfiguration(LlmReasoningConfig.class)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(QueryPlanner.class);
                    assertThat(context).doesNotHaveBean(EvidenceAssessor.class);
                    assertThat(context).doesNotHaveBean(AnswerGenerator.class);
                });
    }

    @Test
    void customPlannerAndAssessorAreNotReplaced() {
        QueryPlanner customPlanner = (question, scope, supplemental) -> List.of();
        EvidenceAssessor customAssessor =
                (subQuestion, evidence) -> new Assessment.Unanswerable("custom assessor");
        AnswerGenerator customGenerator =
                (question, evidence) -> new AnswerDraft.Refused("custom generator");

        new ApplicationContextRunner()
                .withUserConfiguration(LlmReasoningConfig.class)
                .withBean(ChatClient.class, () -> mock(ChatClient.class))
                .withBean(QueryPlanner.class, () -> customPlanner)
                .withBean(EvidenceAssessor.class, () -> customAssessor)
                .withBean(AnswerGenerator.class, () -> customGenerator)
                .run(context -> {
                    assertThat(context).hasSingleBean(QueryPlanner.class);
                    assertThat(context).hasSingleBean(EvidenceAssessor.class);
                    assertThat(context).hasSingleBean(AnswerGenerator.class);
                    assertThat(context.getBean(QueryPlanner.class)).isSameAs(customPlanner);
                    assertThat(context.getBean(EvidenceAssessor.class)).isSameAs(customAssessor);
                    assertThat(context.getBean(AnswerGenerator.class)).isSameAs(customGenerator);
                });
    }
}
