package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchema;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.retrieval.Dimensions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Conversion layer between wire input and the generic dimension map used by retrieval. It
 * normalizes the raw {@code dimensions} map through {@link Dimensions} and validates the result
 * against the relevant knowledge-space schema. Configured spaces accept only their declared
 * dimensions and enforce required dimensions; unconfigured spaces are open and accept any valid
 * dimension keys including an empty map. All failures are user-facing 400 errors.
 */
public final class DimensionScopeResolver {

    private final KnowledgeSpaceSchemaRegistry registry;

    public DimensionScopeResolver(KnowledgeSpaceSchemaRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Resolved query dimensions plus the effective spaces that will actually be searched. */
    public record ResolvedScope(Map<String, String> dimensions, Set<String> effectiveSpaces,
                                Set<String> allowedDimensions) {
    }

    /**
     * Resolves a query scope against the granted knowledge spaces and narrows retrieval to the
     * effective spaces whose schema accepted the query dimensions and satisfied their required
     * dimensions. Open spaces always accept any valid dimensions, including none.
     */
    public ResolvedScope resolveScope(Map<String, String> rawDimensions,
                                      Set<String> grantedSpaces) {
        Objects.requireNonNull(grantedSpaces, "grantedSpaces");
        if (grantedSpaces.isEmpty()) {
            throw new InvalidRequestFieldException("grantedSpaces", "must not be empty");
        }
        Map<String, String> dimensions = normalize(rawDimensions);
        // 1) 先做“未知维度”检查：只要用户被授权的空间里没有任一个开放空间，且维度键不在任何已授权 schema 中，
        //    就按 400 拒绝，而不是悄悄忽略该条件导致检索范围被放宽。
        Set<String> unknown = registry.unknownDimensions(grantedSpaces, dimensions);
        if (!unknown.isEmpty()) {
            throw new InvalidRequestFieldException("dimensions",
                    "unknown dimension(s): " + String.join(", ", unknown));
        }
        // 2) 再筛出真正参与检索的有效空间：配置空间必须同时“声明全部查询维度”且“必填维度齐全”。
        //    后续只把这些 effectiveSpaces 交给检索与推理，绝不能把未通过的授权空间带进去。
        Set<String> effective = registry.effectiveSpaces(grantedSpaces, dimensions);
        if (effective.isEmpty()) {
            throw missingRequiredFailure(grantedSpaces, dimensions);
        }
        // 3) allowedDimensions 只用于推理层约束（例如提示词/校验允许的维度集合），不扩大检索范围。
        Set<String> allowed = registry.allowedDimensions(effective, dimensions);
        return new ResolvedScope(dimensions, effective, allowed);
    }

    /** Resolves document metadata dimensions against the target knowledge space's schema. */
    public Map<String, String> resolveForUpload(String knowledgeSpace,
                                                Map<String, String> rawDimensions) {
        if (knowledgeSpace == null || knowledgeSpace.isBlank()) {
            throw new InvalidRequestFieldException("knowledgeBaseId", "must not be blank");
        }
        // 上传时目标空间由路径唯一确定；schema 为开放 schema 时任何合法维度都被接受，
        // 为配置 schema 时则要求所有键已声明且必填键存在。
        KnowledgeSpaceSchema schema = registry.schemaFor(knowledgeSpace.trim());
        Map<String, String> dimensions = normalize(rawDimensions);
        List<String> unknown = schema.unknownDimensions(dimensions);
        if (!unknown.isEmpty()) {
            throw new InvalidRequestFieldException("dimensions",
                    "unknown dimension(s): " + String.join(", ", unknown));
        }
        List<String> missing = schema.missingRequired(dimensions);
        if (!missing.isEmpty()) {
            throw missingFailure(missing.get(0));
        }
        return dimensions;
    }

    /** null 维度按空 Map 处理（表示不附加维度条件）；标准化失败统一转成 400 字段错误。 */
    private static Map<String, String> normalize(Map<String, String> rawDimensions) {
        if (rawDimensions == null) {
            return Dimensions.of(Map.of());
        }
        try {
            return Dimensions.of(rawDimensions);
        } catch (IllegalArgumentException failure) {
            throw new InvalidRequestFieldException("dimensions", failure.getMessage());
        }
    }

    /**
     * 在没有任何有效空间时构造最可操作的 400 提示：优先找出“维度键都被声明、只差必填项”的候选空间，
     * 并在多个候选中选择缺失项最少的那个，报第一个缺失维度；若连候选空间都没有（例如所有授权空间都因
     * 未知维度被排除或只有开放空间之外的组合），返回通用 schema 不满足提示。
     */
    private InvalidRequestFieldException missingRequiredFailure(Set<String> grantedSpaces,
                                                                Map<String, String> dimensions) {
        List<String> missing = List.of();
        for (String space : grantedSpaces) {
            KnowledgeSpaceSchema schema = registry.schemaFor(space);
            if (!schema.open() && schema.declaresAll(dimensions)) {
                List<String> candidate = schema.missingRequired(dimensions);
                if (missing.isEmpty() || candidate.size() < missing.size()) {
                    missing = candidate;
                }
            }
        }
        if (!missing.isEmpty()) {
            return missingFailure(missing.get(0));
        }
        return new InvalidRequestFieldException("dimensions",
                "do not satisfy any granted knowledge space schema");
    }

    private static InvalidRequestFieldException missingFailure(String dimension) {
        return new InvalidRequestFieldException(dimension,
                "is required by the knowledge space schema");
    }
}
