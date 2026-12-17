package com.rerag.service.reasoning.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PromptNeutralityTest {

    @Test
    void systemPromptsUseDomainNeutralBusinessKnowledgeWording() {
        assertThat(AssessorPrompts.system())
                .contains("业务知识库")
                .doesNotContain("电信");
        assertThat(AnswerPrompts.system())
                .contains("业务知识库")
                .doesNotContain("电信");
        assertThat(PlannerPrompts.system(true))
                .contains("业务知识库")
                .doesNotContain("电信");
        assertThat(PlannerPrompts.system(false))
                .contains("业务知识库")
                .doesNotContain("电信", "产品");
    }
}
