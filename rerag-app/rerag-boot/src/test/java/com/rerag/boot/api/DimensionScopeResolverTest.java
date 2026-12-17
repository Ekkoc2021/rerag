package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DimensionScopeResolverTest {

    private final KnowledgeSpaceSchemaRegistry registry =
            KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(Map.of(
                    "travel", new SpaceDefinition(
                            List.of("city", "employeeLevel", "expenseType"),
                            List.of("city", "employeeLevel")),
                    "city-guide", new SpaceDefinition(List.of("city"), List.of("city")),
                    "general", new SpaceDefinition(List.of("topic"), List.of()))));
    private final DimensionScopeResolver resolver = new DimensionScopeResolver(registry);

    @Test
    void grantedTravelAndRetailQueryOnlyEffectiveTravel() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                null, null, null,
                Map.of("city", "Tbilisi", "employeeLevel", "gold"),
                Set.of("travel", "retail"));

        assertThat(resolved.effectiveSpaces()).containsExactly("travel");
        assertThat(resolved.allowedDimensions())
                .containsExactlyInAnyOrder("city", "employeeLevel", "expenseType");
        assertThat(resolved.dimensions()).containsEntry("city", "Tbilisi");
    }

    @Test
    void grantedTravelAndCityGuideQueryCityOnlyEffectiveCityGuide() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                null, null, null, Map.of("city", "Tbilisi"),
                Set.of("travel", "city-guide"));

        assertThat(resolved.effectiveSpaces()).containsExactly("city-guide");
        assertThat(resolved.allowedDimensions()).containsExactly("city");
    }

    @Test
    void emptyDimensionsOnlyMatchSchemaWithoutRequiredDimensions() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                null, null, null, Map.of(), Set.of("general", "retail"));

        assertThat(resolved.effectiveSpaces()).containsExactly("general");
        assertThat(resolved.allowedDimensions()).containsExactly("topic");

        assertThatThrownBy(() -> resolver.resolveScope(null, null, null, Map.of(),
                Set.of("retail")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("productCode");
    }

    @Test
    void legacyFieldsMergeWithDimensionsAndConflictsAreRejected() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                "A", "GE", "shop", Map.of("product", " A ", "region", "GE"), Set.of("retail"));
        assertThat(resolved.effectiveSpaces()).containsExactly("retail");
        assertThat(resolved.dimensions()).containsEntry("product", "A")
                .containsEntry("channel", "shop");

        assertThatThrownBy(() -> resolver.resolveScope(
                "B", "GE", "shop", Map.of("product", "A"), Set.of("retail")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("product");
    }
}
