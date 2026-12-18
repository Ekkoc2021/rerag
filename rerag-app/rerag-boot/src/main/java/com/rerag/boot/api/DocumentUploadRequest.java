package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Public body for {@code POST /api/v1/knowledge-bases/{knowledgeBaseId}/documents}. The knowledge
 * space is taken from the path; an optional {@code knowledgeSpace} is accepted only to detect a
 * mismatch and can never widen the authorization scope. Exactly one of {@code content} (Markdown
 * and plain text) or {@code contentBase64} (PDF) must be supplied; the parser and ingestion layers
 * enforce content limits and supported extensions. Generic {@code dimensions} are validated against
 * the target knowledge-space schema.
 *
 * <p>字段语义（中文说明）：{@code documentId} + 正整数 {@code version} 唯一标识一个文档版本；
 * {@code filename} 的扩展名决定走文本还是 PDF 解析路径；{@code content}/{@code contentBase64} 二选一；
 * {@code validFrom}/{@code validUntil} 为可选的半开有效期（带时区 ISO-8601，左闭右开）；
 * {@code trustLevel} 缺省为 OFFICIAL；{@code knowledgeSpace} 仅用于和路径中的知识空间做一致性校验；
 * {@code dimensions} 为通用维度 Map，会按目标知识空间 schema 校验未知键与必填键。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DocumentUploadRequest(
        @NotBlank(message = "must not be blank")
        @Size(max = 128, message = "must be at most 128 characters")
        @Pattern(regexp = "[A-Za-z0-9_.-]+",
                message = "must contain only letters, digits, underscore, hyphen or dot")
        String documentId,
        @NotBlank(message = "must not be blank")
        @Size(max = 255, message = "must be at most 255 characters")
        String filename,
        String content,
        String contentBase64,
        @NotNull(message = "must be provided")
        @Positive(message = "must be positive")
        Long version,
        String validFrom,
        String validUntil,
        String trustLevel,
        @Size(max = 64, message = "must be at most 64 characters")
        @Pattern(regexp = "[A-Za-z0-9_-]+",
                message = "must contain only letters, digits, underscore or hyphen")
        String knowledgeSpace,
        Map<String, String> dimensions) {
}
