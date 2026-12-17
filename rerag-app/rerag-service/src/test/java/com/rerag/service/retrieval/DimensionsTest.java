package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DimensionsTest {

    @Test
    void trimsValuesAndReturnsAnImmutableSortedMap() {
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("region", " GE ");
        raw.put("product", " A");
        raw.put("channel", "shop ");

        Map<String, String> normalized = Dimensions.of(raw);

        assertThat(normalized).containsEntry("product", "A")
                .containsEntry("region", "GE")
                .containsEntry("channel", "shop");
        assertThat(new ArrayList<>(normalized.keySet()))
                .containsExactly("channel", "product", "region");
        assertThatThrownBy(() -> normalized.put("city", "Tbilisi"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void equalMapsWithDifferentInsertionOrderAreEqual() {
        Map<String, String> first = new LinkedHashMap<>();
        first.put("city", "Tbilisi");
        first.put("employeeLevel", "gold");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("employeeLevel", "gold");
        second.put("city", "Tbilisi");

        assertThat(Dimensions.of(first)).isEqualTo(Dimensions.of(second));
    }

    @Test
    void emptyMapIsAccepted() {
        assertThat(Dimensions.of(Map.of())).isEmpty();
    }

    @Test
    void rejectsInvalidKeysBlankValuesAndNulCharacters() {
        assertThatThrownBy(() -> Dimensions.of(Map.of("City", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("1city", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city-name", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city", "   ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city", "Tbi\0lisi")))
                .isInstanceOf(IllegalArgumentException.class);
        Map<String, String> nullValue = new LinkedHashMap<>();
        nullValue.put("city", null);
        assertThatThrownBy(() -> Dimensions.of(nullValue))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(null))
                .isInstanceOf(NullPointerException.class);
        assertThat(Dimensions.of(Map.of("employeeLevel", "gold"))).isNotEmpty();
    }

    @Test
    void limitsValueLengthAndRejectsControlCharacters() {
        String max = "x".repeat(Dimensions.MAX_VALUE_LENGTH);
        assertThat(Dimensions.of(Map.of("city", max))).containsEntry("city", max);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city",
                max + "y"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city", "Tbi\tli")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city", "Tbi\nlisi")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Dimensions.of(Map.of("city", "Tbi\u007fli")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
