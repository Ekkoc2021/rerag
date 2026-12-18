package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class KnowledgeSpaceConfigTest {

    @Test
    void bindsBothNestedAndCompactDimensionSchemaConfiguration() {
        new ApplicationContextRunner()
                .withUserConfiguration(KnowledgeSpaceConfig.class)
                .withPropertyValues(
                        "rerag.knowledge-spaces.spaces.travel.dimensions=city,employeeLevel",
                        "rerag.knowledge-spaces.spaces.travel.required-dimensions=city",
                        "rerag.knowledge-spaces.vehicle.dimensions=region,fuelType",
                        "rerag.knowledge-spaces.vehicle.required-dimensions=fuelType")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    KnowledgeSpaceSchemaRegistry registry =
                            context.getBean(KnowledgeSpaceSchemaRegistry.class);
                    assertThat(registry.schemaFor("travel").dimensions())
                            .containsExactly("city", "employeeLevel");
                    assertThat(registry.schemaFor("vehicle").requiredDimensions())
                            .containsExactly("fuelType");
                    assertThat(registry.schemaFor("retail").open()).isTrue();
                    assertThat(registry.schemaFor("retail").dimensions()).isEmpty();
                });
    }

    @Test
    void bindsEnvironmentVariableStyleCompactConfiguration() {
        new ApplicationContextRunner()
                .withUserConfiguration(KnowledgeSpaceConfig.class)
                .withPropertyValues(
                        "RERAG_KNOWLEDGE_SPACES_TRAVEL_DIMENSIONS=city,employeeLevel",
                        "RERAG_KNOWLEDGE_SPACES_TRAVEL_REQUIRED_DIMENSIONS=city")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    KnowledgeSpaceSchemaRegistry registry =
                            context.getBean(KnowledgeSpaceSchemaRegistry.class);
                    assertThat(registry.schemaFor("travel").dimensions())
                            .containsExactly("city", "employeeLevel");
                    assertThat(registry.schemaFor("travel").requiredDimensions())
                            .containsExactly("city");
                });
    }
}
