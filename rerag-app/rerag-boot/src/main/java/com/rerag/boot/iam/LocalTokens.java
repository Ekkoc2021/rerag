package com.rerag.boot.iam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Only high-entropy, server-generated, short-lived tokens. Never use this for human passwords. */
final class LocalTokens {
    private static final SecureRandom RANDOM = new SecureRandom();

    private LocalTokens() {}

    static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean matches(byte[] expected, String header) {
        return expected != null && header != null && header.startsWith("Bearer ")
                && header.length() == 50 && MessageDigest.isEqual(expected, digest(header.substring(7)));
    }
}
