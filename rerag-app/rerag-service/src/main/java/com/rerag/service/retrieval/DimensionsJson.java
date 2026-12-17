package com.rerag.service.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/** Deterministic JSON codec for persisted generic dimension maps. */
public final class DimensionsJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private DimensionsJson() {
    }

    public static String encode(Map<String, String> dimensions) {
        try {
            return MAPPER.writeValueAsString(Dimensions.of(dimensions));
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("dimensions could not be encoded", failure);
        }
    }

    public static Map<String, String> decode(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("dimensions JSON must not be blank");
        }
        try {
            Map<String, String> parsed = MAPPER.readValue(json, MAP_TYPE);
            if (parsed == null) {
                throw new IllegalArgumentException("dimensions JSON must be an object");
            }
            return Dimensions.of(parsed);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("dimensions JSON is malformed", failure);
        }
    }
}
