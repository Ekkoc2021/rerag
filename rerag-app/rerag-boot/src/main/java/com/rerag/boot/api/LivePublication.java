package com.rerag.boot.api;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** Only validated answers reach this buffer. The content is immutable after publication. */
record LivePublication(int first, int last, byte[] bytes) {
    static final int MAX_BYTES = 512 * 1024;

    static LivePublication verified(ObjectMapper json, int first, AnswerResponse response, Object metadata) {
        if (!"ANSWER_READY".equals(response.outcome()) || response.answer() == null
                || response.answer().isBlank() || response.citations().isEmpty()) {
            throw new IllegalStateException("Missing verified evidence");
        }
        String text = response.answer();
        var out = new ByteArrayOutputStream();
        int seq = first;
        for (int pos = 0; pos < text.length();) {
            int end = Math.min(pos + 6, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end++;
            append(out, seq++, "delta", json.writeValueAsString(Map.of("text", text.substring(pos, end))));
            pos = end;
        }
        append(out, seq, "final", json.writeValueAsString(metadata));
        return new LivePublication(first, seq, out.toByteArray());
    }

    private static void append(ByteArrayOutputStream out, int id, String kind, String data) {
        byte[] frame = ("id: " + id + "\nevent: " + kind + "\ndata: " + data + "\n\n")
                .getBytes(StandardCharsets.UTF_8);
        if (frame.length > MAX_BYTES - out.size()) throw new IllegalStateException("Live publication too large");
        out.writeBytes(frame);
    }

    /** Last-Event-ID is exclusive. Never let a client skip straight to an arbitrary byte offset. */
    byte[] after(int seen) {
        if (seen < first || seen >= last) throw new IllegalArgumentException("Invalid delta cursor");
        int skip = seen - first + 1;
        for (int i = 1; i < bytes.length; i++) {
            if (bytes[i - 1] == '\n' && bytes[i] == '\n' && --skip == 0) {
                return Arrays.copyOfRange(bytes, i + 1, bytes.length);
            }
        }
        throw new IllegalStateException("Corrupt live publication");
    }
}
