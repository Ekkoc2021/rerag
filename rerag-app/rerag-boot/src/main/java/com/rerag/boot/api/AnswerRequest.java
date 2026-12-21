package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Public request body for {@code POST /api/v1/answers}. Grants are deliberately absent: they come
 * only from the server-resolved identity, so unknown body properties are ignored rather than
 * merged into the authorization scope. Generic {@code dimensions} are validated against the
 * granted knowledge-space schemas by the mapper; the model never sees or invents them.
 *
 * <p>字段语义（中文说明）：{@code question} 是用户原始问题；{@code dimensions} 是服务端按知识空间 schema
 * 校验过的通用业务维度键值对（全部为字符串），为空/null 表示不附加维度过滤；{@code asOf} 是可选生效时间，
 * 必须是带时区的 ISO-8601 时间，缺省时使用服务端当前时钟。{@code conversationId} 与 {@code requestId}
 * 均为可选：前者选择多轮会话，后者用于会话内幂等重放。请求体中的授权信息（如 grantedSpaces）会被忽略。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AnswerRequest(
        @Size(max = 2000, message = "must be at most 2000 characters")
        String question,
        Map<String, String> dimensions,
        String asOf,
        @Size(max = 256, message = "must be at most 256 characters")
        String conversationId,
        @Size(max = 256, message = "must be at most 256 characters")
        String requestId) {

    /** Compatibility constructor for single-turn requests. */
    public AnswerRequest(String question, Map<String, String> dimensions, String asOf) {
        this(question, dimensions, asOf, null, null);
    }
}
