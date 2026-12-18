package com.rerag.service.config;

import com.rerag.service.retrieval.Dimensions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Declared dimension schema for one knowledge space. A configured space lists the dimension keys
 * it accepts and the subset it requires; lists are validated and stored in declared order as
 * immutable lists. An unconfigured space uses {@link #OPEN}: it accepts any valid dimension keys
 * (including none) and imposes no required dimensions. Conflict detection compares the full
 * dimensions map.
 */
public record KnowledgeSpaceSchema(List<String> dimensions, List<String> requiredDimensions,
                                   boolean open) {

    /** Permissive schema used for spaces without explicit configuration. */
    public static final KnowledgeSpaceSchema OPEN = new KnowledgeSpaceSchema(List.of(), List.of(),
            true);

    public KnowledgeSpaceSchema(List<String> dimensions, List<String> requiredDimensions) {
        this(dimensions, requiredDimensions, false);
    }

    public KnowledgeSpaceSchema {
        if (open) {
            if ((dimensions != null && !dimensions.isEmpty())
                    || (requiredDimensions != null && !requiredDimensions.isEmpty())) {
                throw new IllegalArgumentException(
                        "an open knowledge space schema must not declare dimensions");
            }
            dimensions = List.of();
            requiredDimensions = List.of();
        } else {
            dimensions = normalize(dimensions, "dimensions", true);
            requiredDimensions = normalize(requiredDimensions, "requiredDimensions", false);
            if (!dimensions.containsAll(requiredDimensions)) {
                throw new IllegalArgumentException(
                        "requiredDimensions must be a subset of dimensions");
            }
        }
    }

    public boolean isOpen() {
        return open;
    }

    public Set<String> dimensionSet() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(dimensions));
    }

    /**
     * 查询/文档维度是否全部落在本 schema 声明的键集合内。开放 schema 永远返回 true；
     * 配置 schema 要求传入的每个键都已在 {@code dimensions} 中声明（不会自动补全或忽略未知键）。
     */
    public boolean declaresAll(Map<String, String> map) {
        return open || unknownDimensions(map).isEmpty();
    }

    /**
     * 必填维度是否都已出现在 map 中。这里只检查“键是否存在”，因为 {@link Dimensions#of(Map)}
     * 已保证所有值非空；开放 schema 没有必填项，永远返回 true。
     */
    public boolean satisfiesRequired(Map<String, String> map) {
        return open || missingRequired(map).isEmpty();
    }

    /**
     * 返回 map 中存在但未被本 schema 声明的键（按字典序）。开放 schema 接受任意合法键，返回空列表。
     */
    public List<String> unknownDimensions(Map<String, String> map) {
        Objects.requireNonNull(map, "dimensions");
        if (open) {
            return List.of();
        }
        Set<String> declared = new TreeSet<>(dimensions);
        Set<String> unknown = new TreeSet<>();
        for (String key : map.keySet()) {
            if (!declared.contains(key)) {
                unknown.add(key);
            }
        }
        return List.copyOf(unknown);
    }

    /** 返回必填维度中未出现在 map 里的键，顺序沿用配置中 requiredDimensions 的声明顺序。 */
    public List<String> missingRequired(Map<String, String> map) {
        Objects.requireNonNull(map, "dimensions");
        if (open) {
            return List.of();
        }
        List<String> missing = new ArrayList<>();
        for (String key : requiredDimensions) {
            if (!map.containsKey(key)) {
                missing.add(key);
            }
        }
        return List.copyOf(missing);
    }

    private static List<String> normalize(List<String> values, String name, boolean nonEmpty) {
        if (values == null) {
            if (nonEmpty) {
                throw new IllegalArgumentException(name + " must not be empty");
            }
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null) {
                throw new IllegalArgumentException(name + " must not contain null");
            }
            String trimmed = value.strip();
            Dimensions.requireValidKey(trimmed);
            if (!unique.add(trimmed)) {
                throw new IllegalArgumentException(name + " contains duplicate: " + trimmed);
            }
            normalized.add(trimmed);
        }
        if (nonEmpty && normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        return List.copyOf(normalized);
    }
}
