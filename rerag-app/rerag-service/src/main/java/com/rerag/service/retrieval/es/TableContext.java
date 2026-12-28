package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Restore explicit table conditions on indexed rows without rewriting a published version.
 * A scope is intentionally narrower than the question's grants. Neighbouring rows contribute
 * only their schema, never cell values. An ambiguous or broken run leaves the row untouched.
 */
final class TableContext {
    private static final Pattern ANCHOR = Pattern.compile("^(.*)#L([1-9][0-9]{0,7})-L\\2$");
    private static final Pattern CAPTION = Pattern.compile(
            "下表|以下表格|表中(?:价格|金额|费用)|本表|^(?:适用条件|适用范围|计费说明|表注)[:：]");
    private static final int LOOKBACK = 36;
    static final int MAX_ANCHORS = 512;

    private record Scope(String doc, String space, long version, String heading, Map<String, String> dimensions,
                         Instant from, Instant until, TrustLevel trust) {}
    private record Position(Scope scope, int line) {}
    private final Map<Position, List<String>> lines = new HashMap<>();

    TableContext(List<IndexedChunk> chunks) {
        for (var chunk : chunks) {
            var pos = position(chunk);
            if (pos != null) lines.computeIfAbsent(pos,k -> new ArrayList<>()).add(chunk.hit().text());
        }
    }

    private static Position position(IndexedChunk chunk) {
        var h = chunk.hit();
        var anchor = ANCHOR.matcher(h.sourceAnchor());
        int separator = h.chunkId().indexOf(':');
        if (separator <= 0 || !anchor.matches()) return null;
        return new Position(new Scope(h.chunkId().substring(0,separator),chunk.space(),h.documentVersion(),
                anchor.group(1),h.dimensions(),h.validFrom(),h.validUntil(),h.trust()),Integer.parseInt(anchor.group(2)));
    }

    /** Parser row format uses "column: value; column: value" on the last line. */
    private static List<String> schema(String text) {
        String row = text.substring(text.lastIndexOf('\n')+1);
        if (!row.contains("; ")) return List.of();
        var fields = new ArrayList<String>();
        for (String field : row.split("; ",-1)) {
            int end = field.indexOf(": ");
            if (end < 1 || end > 80) return List.of();
            fields.add(field.substring(0,end));
        }
        return fields;
    }

    static Set<String> anchors(List<IndexedChunk> hits) {
        Set<String> anchors = new TreeSet<>();
        for (var chunk : hits) {
            var pos = position(chunk);
            if (pos == null || schema(chunk.hit().text()).isEmpty()) continue;
            for (int line = Math.max(1,pos.line()-LOOKBACK); line < pos.line(); line++) {
                anchors.add(pos.scope().heading() + "#L" + line + "-L" + line);
                if (anchors.size() > MAX_ANCHORS) return Set.of();
            }
        }
        return anchors;
    }

    EvidenceHit enrich(IndexedChunk chunk) {
        EvidenceHit h = chunk.hit();
        var pos = position(chunk);
        var fields = schema(h.text());
        if (pos == null || fields.isEmpty()) return h;
        int first = pos.line();
        int floor = Math.max(1,pos.line()-LOOKBACK);
        while (first > floor) {
            var previous = lines.get(new Position(pos.scope(),first-1));
            if (previous == null) break;
            if (previous.size() != 1 || !schema(previous.getFirst()).equals(fields)) return h;
            first--;
        }
        // The Markdown header and separator occupy two lines. Permit one optional blank line.
        for (int line = first-2; line >= Math.max(first-4,floor); line--) {
            var values = lines.get(new Position(pos.scope(),line));
            if (values == null) continue;
            if (line == first-2 || values.size() != 1) return h;
            String caption = values.getFirst().strip();
            if (caption.length() > 240 || caption.contains("\n") || !CAPTION.matcher(caption).find()
                    || !schema(caption).isEmpty() || h.text().contains(caption)) return h;
            return new EvidenceHit(h.chunkId(),h.documentVersion(),h.sourceAnchor(),
                    h.text() + "\n表格说明（原文 L" + line + "）：" + caption,
                    h.dimensions(),h.validFrom(),h.validUntil(),h.trust());
        }
        return h;
    }
}
