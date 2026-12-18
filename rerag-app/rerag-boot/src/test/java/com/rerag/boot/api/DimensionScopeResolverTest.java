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
                    "general", new SpaceDefinition(List.of("topic"), List.of()),
                    "retail", new SpaceDefinition(
                            List.of("product", "region", "channel"),
                            List.of("product", "region", "channel")))));
    private final DimensionScopeResolver resolver = new DimensionScopeResolver(registry);

    @Test
    void queryOnlyMatchesConfiguredSpacesThatAcceptTheDimensions() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                Map.of("city", "Tbilisi", "employeeLevel", "gold"),
                Set.of("travel", "city-guide"));

        assertThat(resolved.effectiveSpaces()).containsExactly("travel");
        assertThat(resolved.allowedDimensions())
                .containsExactlyInAnyOrder("city", "employeeLevel", "expenseType");
        assertThat(resolved.dimensions()).containsEntry("city", "Tbilisi");
    }

    @Test
    void cityOnlyQueryMatchesOnlyCityGuideAmongConfiguredSpaces() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                Map.of("city", "Tbilisi"), Set.of("travel", "city-guide"));

        assertThat(resolved.effectiveSpaces()).containsExactly("city-guide");
        assertThat(resolved.allowedDimensions()).containsExactly("city");
    }

    @Test
    void emptyDimensionsOnlyMatchSchemasWithoutRequiredDimensions() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                Map.of(), Set.of("general", "retail"));

        assertThat(resolved.effectiveSpaces()).containsExactly("general");
        assertThat(resolved.allowedDimensions()).containsExactly("topic");

        assertThatThrownBy(() -> resolver.resolveScope(Map.of(), Set.of("retail")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("product");
    }

    @Test
    void resolvesDimensionsOnlyAndTrimsValues() {
        DimensionScopeResolver.ResolvedScope resolved = resolver.resolveScope(
                Map.of("product", " A ", "region", "GE", "channel", "shop"),
                Set.of("retail"));

        assertThat(resolved.effectiveSpaces()).containsExactly("retail");
        assertThat(resolved.dimensions()).containsEntry("product", "A")
                .containsEntry("region", "GE").containsEntry("channel", "shop");
    }

    @Test
    void unknownDimensionsAreRejectedForConfiguredSpaces() {
        assertThatThrownBy(() -> resolver.resolveScope(
                Map.of("city", "Tbilisi", "unknown", "x"), Set.of("travel")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("unknown");
    }

    @Test
    void openSpaceAcceptsArbitraryAndEmptyDimensions() {
        DimensionScopeResolver.ResolvedScope arbitrary = resolver.resolveScope(
                Map.of("anything", "x", "another", "y"), Set.of("open-space"));
        assertThat(arbitrary.effectiveSpaces()).containsExactly("open-space");
        assertThat(arbitrary.dimensions())
                .containsEntry("anything", "x").containsEntry("another", "y");
        assertThat(arbitrary.allowedDimensions()).containsExactly("another", "anything");

        DimensionScopeResolver.ResolvedScope empty =
                resolver.resolveScope(Map.of(), Set.of("open-space"));
        assertThat(empty.effectiveSpaces()).containsExactly("open-space");
        assertThat(empty.dimensions()).isEmpty();
        assertThat(empty.allowedDimensions()).isEmpty();

        assertThatThrownBy(() -> resolver.resolveScope(
                Map.of("anything", "x"), Set.of("travel")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("unknown");
    }

    @Test
    void uploadScopeValidatesAgainstConfiguredOrOpenSchema() {
        assertThat(resolver.resolveForUpload("retail",
                Map.of("product", "A", "region", "GE", "channel", "shop")))
                .containsEntry("product", "A");
        assertThat(resolver.resolveForUpload("open-space",
                Map.of("anything", "x"))).containsEntry("anything", "x");
        assertThat(resolver.resolveForUpload("open-space", Map.of())).isEmpty();

        assertThatThrownBy(() -> resolver.resolveForUpload("retail",
                Map.of("region", "GE", "channel", "shop")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("product");
        assertThatThrownBy(() -> resolver.resolveForUpload("retail",
                Map.of("product", "A", "region", "GE", "channel", "shop", "extra", "x")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .hasMessageContaining("extra");
    }
}
