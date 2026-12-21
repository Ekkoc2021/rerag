package com.rerag.service.context;

/**
 * Deterministic local token estimate: every non-ASCII code point counts as one token and every
 * run of ASCII characters counts as one token per four characters (rounded up). Good enough for
 * budgeting without invoking a model tokenizer.
 */
public final class CharBasedTokenEstimator implements TokenEstimator {

    @Override
    public int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int tokens = 0;
        int asciiRun = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint < 128) {
                asciiRun++;
            } else {
                tokens += asciiTokens(asciiRun);
                asciiRun = 0;
                tokens++;
            }
        }
        return tokens + asciiTokens(asciiRun);
    }

    private static int asciiTokens(int length) {
        return (length + 3) / 4;
    }
}
