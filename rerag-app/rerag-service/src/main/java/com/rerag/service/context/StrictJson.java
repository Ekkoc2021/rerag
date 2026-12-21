package com.rerag.service.context;

import java.util.regex.Pattern;

/**
 * Strict JSON-object gate for model output. Spring AI's default converter is more permissive
 * (it tolerates markdown fences, thinking blocks and surrounding prose); context rewriting and
 * summarization require the raw trimmed content to be one bare JSON object.
 */
final class StrictJson {

    private static final Pattern THINK_BLOCK =
            Pattern.compile("(?i)<\\s*/?\\s*think(?:ing)?\\b");

    private StrictJson() {
    }

    static boolean isStrictJsonObject(String raw) {
        if (raw == null) {
            return false;
        }
        String trimmed = raw.strip();
        if (trimmed.length() < 2 || trimmed.charAt(0) != '{'
                || trimmed.charAt(trimmed.length() - 1) != '}') {
            return false;
        }
        if (trimmed.contains("```") || THINK_BLOCK.matcher(trimmed).find()) {
            return false;
        }
        return true;
    }
}
