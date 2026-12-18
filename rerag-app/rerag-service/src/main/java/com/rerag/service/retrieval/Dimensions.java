package com.rerag.service.retrieval;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Normalization and validation for generic retrieval dimensions. A dimension map is a small,
 * server-trusted value object: keys must be identifiers (lower-case start, then letters/digits/
 * underscore), values are trimmed, bounded to {@value #MAX_VALUE_LENGTH} code points and must not
 * be blank or contain control characters. The returned map is immutable and iterates in sorted key
 * order so equality, cache keys, JSON serialization and prompt rendering are deterministic.
 */
public final class Dimensions {

    public static final int MAX_VALUE_LENGTH = 256;
    public static final Pattern KEY_PATTERN = Pattern.compile("[a-z][A-Za-z0-9_]{0,63}");

    private Dimensions() {
    }

    public static boolean isValidKey(String key) {
        return key != null && KEY_PATTERN.matcher(key).matches();
    }

    public static void requireValidKey(String key) {
        if (!isValidKey(key)) {
            throw new IllegalArgumentException("dimension key is invalid: " + key);
        }
    }

    /**
     * 校验并标准化一组通用维度。键必须符合 {@link #KEY_PATTERN}；值会去除首尾空白（trim）后要求非空、
     * 不含控制字符或 NUL，且不超过 {@value #MAX_VALUE_LENGTH} 个 Unicode 码点。
     * 返回按键字典序排列的不可变 Map：后续的相等比较、缓存键、存库 JSON 与提示词渲染都依赖这一稳定顺序，
     * 调用方不应再修改或重新排序。
     */
    public static Map<String, String> of(Map<String, String> raw) {
        Objects.requireNonNull(raw, "dimensions");
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                throw new IllegalArgumentException("dimension key must not be null");
            }
            requireValidKey(key);
            String value = entry.getValue();
            if (value == null) {
                throw new IllegalArgumentException("dimension " + key + " must not be null");
            }
            if (value.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("dimension " + key + " must not contain NUL");
            }
            if (hasControlCharacter(value)) {
                throw new IllegalArgumentException(
                        "dimension " + key + " must not contain control characters");
            }
            String trimmed = value.strip();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("dimension " + key + " must not be blank");
            }
            if (trimmed.codePointCount(0, trimmed.length()) > MAX_VALUE_LENGTH) {
                throw new IllegalArgumentException("dimension " + key
                        + " exceeds the maximum length of " + MAX_VALUE_LENGTH);
            }
            sorted.put(key, trimmed);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    private static boolean hasControlCharacter(String value) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current < 0x20 || current == 0x7f) {
                return true;
            }
        }
        return false;
    }
}
