package com.rerag.service.ticket;

import java.text.Normalizer;

/**
 * Canonical key for ticket question dedupe: Unicode NFKC, collapse runs of whitespace to one
 * space, trim, and lowercase ASCII letters only (non-ASCII case is preserved so scripts without
 * case are untouched). Null is treated as the empty string.
 */
public final class QuestionNormalizer {

    private QuestionNormalizer() {
    }

    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder(normalized.length());
        boolean pendingSpace = false;
        boolean started = false;
        int index = 0;
        while (index < normalized.length()) {
            int codePoint = normalized.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                if (started) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            started = true;
            if (codePoint >= 'A' && codePoint <= 'Z') {
                out.append((char) (codePoint + ('a' - 'A')));
            } else {
                out.appendCodePoint(codePoint);
            }
        }
        return out.toString();
    }
}
