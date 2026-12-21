package com.rerag.service.context;

import com.fasterxml.jackson.databind.JsonNode;

/** Shared shape validation for untrusted third-party context JSON responses. */
final class ExternalContextJson {

    private ExternalContextJson() {
    }

    static JsonNode requireObject(JsonNode node, String description) {
        if (node == null || !node.isObject()) {
            throw ExternalContextException.invalidResponse(
                    description + " must be a JSON object");
        }
        return node;
    }

    static JsonNode requireArray(JsonNode object, String field) {
        JsonNode array = object.get(field);
        if (array == null || !array.isArray()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be an array");
        }
        return array;
    }

    static String requiredIdentifier(JsonNode object, String field, int maxCodePoints) {
        String value = requiredString(object, field);
        if (ContextSanitizer.hasControlCharacter(value)) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' contains control characters");
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must not be blank");
        }
        if (trimmed.codePointCount(0, trimmed.length()) > maxCodePoints) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' is too long");
        }
        return trimmed;
    }

    static String optionalIdentifier(JsonNode object, String field, int maxCodePoints) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be a string");
        }
        String value = node.asText();
        if (ContextSanitizer.hasControlCharacter(value)) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' contains control characters");
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.codePointCount(0, trimmed.length()) > maxCodePoints) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' is too long");
        }
        return trimmed;
    }

    static String requiredString(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be a string");
        }
        return node.asText();
    }

    static String optionalString(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be a string");
        }
        return node.asText();
    }

    static Long optionalNonNegativeLong(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be an integer");
        }
        long value = node.asLong();
        if (value < 0) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must not be negative");
        }
        return value;
    }

    static Long requiredNonNegativeLong(JsonNode object, String field) {
        Long value = optionalNonNegativeLong(object, field);
        if (value == null) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' is required");
        }
        return value;
    }

    static Integer optionalNonNegativeInt(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be an integer");
        }
        int value = node.asInt();
        if (value < 0) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must not be negative");
        }
        return value;
    }

    static void validateOptionalFiniteNumber(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isNumber() || !Double.isFinite(node.asDouble())) {
            throw ExternalContextException.invalidResponse(
                    "response field '" + field + "' must be a finite number");
        }
    }
}
