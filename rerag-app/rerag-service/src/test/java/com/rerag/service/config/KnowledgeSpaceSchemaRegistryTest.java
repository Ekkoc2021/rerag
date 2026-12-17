package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KnowledgeSpaceSchemaRegistryTest {

    @Test
    void unconfiguredSpacesUseTheLegacySchema() {
        KnowledgeSpaceSchema schema =
                new KnowledgeSpaceSchemaRegistry(Map.of()).schemaFor("retail");

        assertThat(schema.dimensions()).containsExactly("product", "region", "channel");
        assertThat(schema.requiredDimensions())
                .containsExactly("product", "region", "channel");
    }

    @Test
    void configuredSpaceUsesItsDeclaredRequiredDimensions() {
        KnowledgeSpaceSchemaRegistry registry = registry(Map.of("travel", new SpaceDefinition(
                List.of("city", "employeeLevel", "expenseType"),
                List.of("city", "employeeLevel"))));

        KnowledgeSpaceSchema schema = registry.schemaFor("travel");

        assertThat(schema.dimensions())
                .containsExactly("city", "employeeLevel", "expenseType");
        assertThat(schema.requiredDimensions()).containsExactly("city", "employeeLevel");
        assertThat(schema.unknownDimensions(Map.of("city", "Tbilisi"))).isEmpty();
        assertThat(schema.missingRequired(Map.of("city", "Tbilisi", "employeeLevel", "gold")))
                .isEmpty();
        assertThat(schema.missingRequired(Map.of("city", "Tbilisi")))
                .containsExactly("employeeLevel");
        assertThat(schema.unknownDimensions(Map.of("city", "Tbilisi", "product", "A")))
                .containsExactly("product");
    }

    @Test
    void rejectsInvalidDimensionConfiguration() {
        assertThatThrownBy(() -> registry(Map.of("travel", new SpaceDefinition(
                List.of("City"), List.of("City")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry(Map.of("travel", new SpaceDefinition(
                List.of("city"), List.of("employeeLevel")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry(Map.of("travel", new SpaceDefinition(
                List.of("city", "city"), List.of("city")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry(Map.of("travel", new SpaceDefinition(
                List.of("city"), List.of("city", "city")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry(Map.of("travel", new SpaceDefinition(
                List.of(), List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry(Map.of("bad space", new SpaceDefinition(
                List.of("city"), List.of("city")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void effectiveSpacesNarrowRetrievalToMatchingSchemas() {
        KnowledgeSpaceSchemaRegistry registry = registry(Map.of(
                "travel", new SpaceDefinition(
                        List.of("city", "employeeLevel", "expenseType"),
                        List.of("city", "employeeLevel")),
                "city-guide", new SpaceDefinition(List.of("city"), List.of("city")),
                "general", new SpaceDefinition(List.of("topic"), List.of())));

        assertThat(registry.effectiveSpaces(Set.of("travel", "retail"),
                Map.of("city", "Tbilisi", "employeeLevel", "gold")))
                .containsExactly("travel");
        assertThat(registry.effectiveSpaces(Set.of("travel", "city-guide"),
                Map.of("city", "Tbilisi")))
                .containsExactly("city-guide");
        assertThat(registry.effectiveSpaces(Set.of("general"), Map.of()))
                .containsExactly("general");
        assertThat(registry.effectiveSpaces(Set.of("retail"), Map.of()))
                .isEmpty();
    }

    @Test
    void legacyIngestRequiresProductRegionChannelAndRejectsUnknownDimensions() {
        KnowledgeSpaceSchema legacy =
                new KnowledgeSpaceSchemaRegistry(Map.of()).schemaFor("retail");

        assertThat(legacy.missingRequired(Map.of("region", "GE", "channel", "shop")))
                .containsExactly("product");
        assertThat(legacy.unknownDimensions(Map.of("city", "Tbilisi")))
                .containsExactly("city");
    }

    private static KnowledgeSpaceSchemaRegistry registry(
            Map<String, KnowledgeSpaceProperties.SpaceDefinition> spaces) {
        return KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(spaces));
    }
}
