package com.rerag.service.ingest;

import com.rerag.service.retrieval.EmbeddingProvider;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Split only after the parser has accepted the document and its size. */
public enum ChunkStrategy {
    STRUCTURED, FIXED, RECURSIVE, PARENT, SEMANTIC;

    private static final Pattern CHILD = Pattern.compile("pc_(\\d{1,4})_(\\d{1,4})_[0-9a-f]{64}");

    public List<ParsedChunk> split(String source, List<ParsedChunk> parsed, EmbeddingProvider provider) {
        if (this == STRUCTURED || parsed.isEmpty()) return parsed;
        if (this == SEMANTIC) return semantic(parsed, provider);
        String text = source.replace("\r\n", "\n").replace('\r','\n');
        var out = new ArrayList<ParsedChunk>();
        int line = 1;
        for (int start = 0; start < text.length();) {
            int end = next(text, start, this == PARENT ? 1000 : 500, this != FIXED);
            String parent = text.substring(start, end);
            String anchor = "L" + line + "-L" + (line + lines(parent.stripTrailing()));
            String id = hash(name() + ":" + start + ":" + parent);
            if (this == PARENT) {
                for (int pos = 0; pos < parent.length();) {
                    int stop = next(parent, pos, 250, true);
                    if (!parent.substring(pos, stop).isBlank()) {
                        String child = "pc_" + pos + "_" + stop + "_" + id;
                        out.add(new ParsedChunk(child, "PARAGRAPH", List.of(), parent, anchor));
                    }
                    if (stop == parent.length()) break;
                    pos = parent.offsetByCodePoints(stop, -24);
                }
            } else if (!parent.isBlank()) out.add(new ParsedChunk(id,"PARAGRAPH",List.of(),parent,anchor));
            if (end == text.length()) break;
            int resume = text.offsetByCodePoints(end, -50);
            line += lines(text.substring(start, resume));
            start = resume;
        }
        return List.copyOf(out);
    }

    private static int lines(String t) { return (int) t.chars().filter(c -> c == '\n').count(); }

    private static int next(String text, int start, int limit, boolean recursive) {
        int end = start;
        for (int i = 0; i < limit && end < text.length(); i++) end = text.offsetByCodePoints(end, 1);
        if (end == text.length() || !recursive) return end;
        for (String sep : List.of("\n\n", "\n", "。", ". ", " ")) {
            int pos = text.substring(start, end).lastIndexOf(sep);
            if (pos >= limit / 2) return start + pos + sep.length();
        }
        return end;
    }

    public static String embeddingInput(String key, String text) {
        var range = CHILD.matcher(key.substring(key.lastIndexOf(':') + 1));
        if (!range.matches()) return text;
        return text.substring(Integer.parseInt(range.group(1)), Integer.parseInt(range.group(2)));
    }

    private static List<ParsedChunk> semantic(List<ParsedChunk> parts, EmbeddingProvider provider) {
        if (parts.size() > 4096) throw new IllegalArgumentException("Too many semantic segments");
        var vectors = provider.embedAll(parts.stream().map(ParsedChunk::text).toList());
        if (vectors.size() != parts.size()) throw new IllegalStateException("Missing chunk vectors");
        var out = new ArrayList<ParsedChunk>();
        for (int i = 0; i < parts.size();) {
            var first = parts.get(i);
            var text = new StringBuilder(first.text());
            int j = i + 1;
            while (j < parts.size() && first.chunkType().equals("PARAGRAPH")
                    && parts.get(j).chunkType().equals("PARAGRAPH")
                    && first.headingPath().equals(parts.get(j).headingPath())
                    && text.length() + 2 + parts.get(j).text().length() <= 900
                    && cosine(vectors.get(j - 1), vectors.get(j)) >= .62) {
                text.append("\n\n").append(parts.get(j++).text());
            }
            String anchor = first.sourceAnchor();
            if (j > i + 1) anchor = anchor.split("-")[0] + "-" +
                    parts.get(j-1).sourceAnchor().replaceFirst("^.*-", "");
            out.add(new ParsedChunk(hash("semantic:" + first.chunkId() + ":" + text),
                    first.chunkType(), first.headingPath(), text.toString(), anchor));
            i = j;
        }
        return List.copyOf(out);
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length != b.length) throw new IllegalStateException("Vector dimensions differ");
        double dot = 0, x = 0, y = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i];
        }
        return x == 0 || y == 0 ? 0 : dot / Math.sqrt(x*y);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
