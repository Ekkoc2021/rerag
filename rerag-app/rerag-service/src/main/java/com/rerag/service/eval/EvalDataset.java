package com.rerag.service.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.retrieval.Dimensions;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable evaluation dataset loaded from a JSON array of cases. Validation fails fast on
 * malformed JSON, a non-array or empty root, missing/blank/wrong-typed required fields, unknown
 * JSON fields, unknown categories or refusal reasons, answer cases without expected keywords, and
 * duplicate case ids. Expected keywords and granted spaces are trimmed on load.
 */
public record EvalDataset(List<EvalCase> cases) {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> KNOWN_FIELDS = Set.of(
            "id", "category", "question", "productCode", "region", "channel", "dimensions",
            "asOf", "expectedKeywords", "expectedCitationDocumentId", "shouldRefuse",
            "expectedRefusalReason", "grantedSpaces");

    public EvalDataset {
        Objects.requireNonNull(cases, "cases");
        for (EvalCase evalCase : cases) {
            Objects.requireNonNull(evalCase, "cases must not contain null");
        }
        cases = List.copyOf(cases);
    }

    public static EvalDataset load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        return fromJson(Files.readString(path, StandardCharsets.UTF_8));
    }

    public static EvalDataset fromJson(String json) {
        if (json == null) {
            throw new EvalDatasetException("Eval dataset JSON must not be null");
        }
        JsonNode root = parseRoot(json);
        if (!root.isArray()) {
            throw new EvalDatasetException("Eval dataset root must be a JSON array");
        }
        if (root.size() == 0) {
            throw new EvalDatasetException("Eval dataset must not be empty");
        }
        List<EvalCase> cases = new ArrayList<>(root.size());
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < root.size(); index++) {
            EvalCase evalCase = parseCase(root.get(index), index);
            if (!ids.add(evalCase.id())) {
                throw new EvalDatasetException("Duplicate eval case id: " + evalCase.id());
            }
            cases.add(evalCase);
        }
        return new EvalDataset(cases);
    }

    private static JsonNode parseRoot(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root == null) {
                throw new EvalDatasetException("Eval dataset root must be a JSON array");
            }
            return root;
        } catch (JsonProcessingException e) {
            throw new EvalDatasetException("Invalid eval dataset JSON: " + e.getOriginalMessage(), e);
        }
    }

    private static EvalCase parseCase(JsonNode node, int index) {
        if (node == null || !node.isObject()) {
            throw new EvalDatasetException("Eval case at index " + index + " must be a JSON object");
        }
        String context = "at index " + index;
        String id = requiredText(node, "id", context);
        String caseContext = "case '" + id + "'";
        rejectUnknownFields(node, caseContext);
        EvalCategory category = parseCategory(node, caseContext);
        try {
            Map<String, String> dimensions = parseDimensions(node, caseContext);
            String productCode;
            String region;
            String channel;
            if (dimensions == null) {
                productCode = requiredText(node, "productCode", caseContext);
                region = requiredText(node, "region", caseContext);
                channel = requiredText(node, "channel", caseContext);
            } else {
                dimensions = mergeLegacyDimensions(node, dimensions, caseContext);
                productCode = optionalText(node, "productCode", caseContext);
                region = optionalText(node, "region", caseContext);
                channel = optionalText(node, "channel", caseContext);
            }
            EvalCase evalCase = new EvalCase(
                    id,
                    category,
                    requiredText(node, "question", caseContext),
                    productCode,
                    region,
                    channel,
                    parseAsOf(requiredText(node, "asOf", caseContext), caseContext),
                    parseKeywords(node, caseContext),
                    parseOptionalText(node, "expectedCitationDocumentId", caseContext),
                    parseShouldRefuse(node, caseContext),
                    parseExpectedRefusalReason(node, caseContext),
                    parseGrantedSpaces(node, caseContext),
                    dimensions);
            return evalCase;
        } catch (EvalDatasetException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new EvalDatasetException(caseContext + ": " + e.getMessage(), e);
        }
    }

    private static Map<String, String> parseDimensions(JsonNode node, String context) {
        JsonNode value = node.get("dimensions");
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isObject()) {
            throw new EvalDatasetException("Eval " + context
                    + " field 'dimensions' must be an object of strings");
        }
        Map<String, String> dimensions = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!field.getValue().isTextual()) {
                throw new EvalDatasetException("Eval " + context
                        + " field 'dimensions." + field.getKey() + "' must be a string");
            }
            dimensions.put(field.getKey(), field.getValue().asText());
        }
        try {
            return Dimensions.of(dimensions);
        } catch (IllegalArgumentException failure) {
            throw new EvalDatasetException("Eval " + context + " field 'dimensions' is invalid: "
                    + failure.getMessage(), failure);
        }
    }

    private static Map<String, String> mergeLegacyDimensions(JsonNode node,
                                                             Map<String, String> dimensions,
                                                             String context) {
        Map<String, String> merged = new LinkedHashMap<>(dimensions);
        putLegacyDimension(node, merged, "product", "productCode", context);
        putLegacyDimension(node, merged, "region", "region", context);
        putLegacyDimension(node, merged, "channel", "channel", context);
        try {
            return Dimensions.of(merged);
        } catch (IllegalArgumentException failure) {
            throw new EvalDatasetException("Eval " + context + " field 'dimensions' is invalid: "
                    + failure.getMessage(), failure);
        }
    }

    private static void putLegacyDimension(JsonNode node, Map<String, String> merged, String key,
                                           String field, String context) {
        String value = optionalText(node, field, context);
        if (value == null) {
            return;
        }
        String existing = merged.get(key);
        if (existing != null && !existing.equals(value)) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' conflicts with dimensions." + key);
        }
        merged.put(key, value);
    }

    private static String optionalText(JsonNode node, String field, String context) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must be a string");
        }
        String text = value.asText();
        if (text.isBlank()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must not be blank when present");
        }
        return text.trim();
    }

    private static void rejectUnknownFields(JsonNode node, String context) {
        Iterator<String> fieldNames = node.fieldNames();
        while (fieldNames.hasNext()) {
            String field = fieldNames.next();
            if (!KNOWN_FIELDS.contains(field)) {
                throw new EvalDatasetException("Eval " + context + " has unknown field '" + field
                        + "'");
            }
        }
    }

    private static String requiredText(JsonNode node, String field, String context) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            throw new EvalDatasetException("Eval " + context + " is missing required field '"
                    + field + "'");
        }
        if (!value.isTextual()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must be a string");
        }
        String text = value.asText();
        if (text.isBlank()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must not be blank");
        }
        return text.trim();
    }

    private static EvalCategory parseCategory(JsonNode node, String context) {
        String raw = requiredText(node, "category", context);
        try {
            return EvalCategory.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new EvalDatasetException("Eval " + context + " has unknown category '" + raw
                    + "'", e);
        }
    }

    private static Instant parseAsOf(String raw, String context) {
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException e) {
            throw new EvalDatasetException("Eval " + context
                    + " field 'asOf' must be an ISO-8601 date-time with an offset: '" + raw + "'",
                    e);
        }
    }

    private static List<String> parseKeywords(JsonNode node, String context) {
        JsonNode value = node.get("expectedKeywords");
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new EvalDatasetException("Eval " + context
                    + " field 'expectedKeywords' must be an array of strings");
        }
        List<String> keywords = new ArrayList<>(value.size());
        for (JsonNode item : value) {
            if (item == null || !item.isTextual() || item.asText().isBlank()) {
                throw new EvalDatasetException("Eval " + context
                        + " field 'expectedKeywords' must contain non-blank strings");
            }
            keywords.add(item.asText());
        }
        return List.copyOf(keywords);
    }

    private static String parseOptionalText(JsonNode node, String field, String context) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must be a string");
        }
        String text = value.asText();
        if (text.isBlank()) {
            throw new EvalDatasetException("Eval " + context + " field '" + field
                    + "' must not be blank when present");
        }
        return text.trim();
    }

    private static boolean parseShouldRefuse(JsonNode node, String context) {
        JsonNode value = node.get("shouldRefuse");
        if (value == null || value.isNull()) {
            return false;
        }
        if (!value.isBoolean()) {
            throw new EvalDatasetException("Eval " + context
                    + " field 'shouldRefuse' must be a boolean");
        }
        return value.booleanValue();
    }

    private static RefusalReason parseExpectedRefusalReason(JsonNode node, String context) {
        String raw = parseOptionalText(node, "expectedRefusalReason", context);
        if (raw == null) {
            return null;
        }
        try {
            return RefusalReason.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new EvalDatasetException("Eval " + context
                    + " has unknown expectedRefusalReason '" + raw + "'", e);
        }
    }

    private static Set<String> parseGrantedSpaces(JsonNode node, String context) {
        JsonNode value = node.get("grantedSpaces");
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isArray()) {
            throw new EvalDatasetException("Eval " + context
                    + " field 'grantedSpaces' must be an array of strings");
        }
        Set<String> spaces = new LinkedHashSet<>();
        for (JsonNode item : value) {
            if (item == null || !item.isTextual() || item.asText().isBlank()) {
                throw new EvalDatasetException("Eval " + context
                        + " field 'grantedSpaces' must contain non-blank strings");
            }
            spaces.add(item.asText());
        }
        return Collections.unmodifiableSet(spaces);
    }
}
