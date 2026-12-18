package com.rerag.service.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/**
 * 持久化通用维度 Map 的确定性 JSON 编解码器。
 *
 * <p>编码前会先经过 {@link Dimensions#of(Map)} 标准化：键按字典序输出、值去除首尾空白，因此同一组维度在
 * PostgreSQL 的 {@code dimensions} 列中总是得到相同文本。解码时同样再次调用 {@code Dimensions#of}
 * 校验键名、非空值与长度，避免历史脏数据绕过领域约束进入检索。空对象在业务上表示“不带任何维度条件”，
 * 与 null/空白 JSON 不同，后者会被拒绝。
 */
public final class DimensionsJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private DimensionsJson() {
    }

    /** 标准化并编码为按键排序的 JSON 对象；非法维度会抛出 {@link IllegalArgumentException}。 */
    public static String encode(Map<String, String> dimensions) {
        try {
            return MAPPER.writeValueAsString(Dimensions.of(dimensions));
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("dimensions could not be encoded", failure);
        }
    }

    /** 解码并重新执行 {@link Dimensions#of(Map)} 校验；空白、非对象或非法维度均抛错。 */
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
