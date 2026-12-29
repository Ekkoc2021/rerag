package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Lossless rendering for paired, fixed-format tariff rows after evidence selection.
 * No free-text instructions or quantities from the question are copied to the answer. */
final class VenueComparison {
    private static final String NAME = "[\\p{IsHan}A-Za-z0-9-]{1,24}(?:厅|馆|室)";
    private static final Pattern ASK = Pattern.compile(
            "(?:请问)?工作日(?:[一二三四五六七八九十百两0-9]{1,6}人(?:会议|参会)?)?[，, ]*"
            + "(?:请)?(?:对比|比较|列出)(" + NAME + ")(?:和|与|、)(" + NAME + ")(?:的)?(?:容量|人数上限)"
            + "(?:以及|和|与|并(?:给出|列出|说明))(?:各自)?每小时(?:租金|费用|价格)[。？?]?");
    private static final Pattern ROW = Pattern.compile(
            "(?<site>[\\p{IsHan}A-Za-z0-9-]{1,24}园区)?(?<name>" + NAME + ")"
            + "(?:可容纳|容纳上限为)\\h*[1-9][0-9]{0,4}\\h*人，工作日每小时租金\\h*"
            + "(?:0|[1-9][0-9]{0,6})(?:\\.[0-9]{1,2})?\\h*元(?:，含投影设备使用费)?。");

    private VenueComparison() {}

    static Optional<AnswerDraft.Answered> extract(String question, List<EvidenceHit> evidence) {
        if (evidence.size() != 2 || question.length() > 120) return Optional.empty();
        var ask = ASK.matcher(question.strip());
        if (!ask.matches() || ask.group(1).equals(ask.group(2))) return Optional.empty();
        var numbered = EvidenceNumbering.number(evidence);
        var lines = new java.util.HashMap<String, String>();
        String site = null;
        for (var entry : numbered.entrySet()) {
            var hit = entry.getValue();
            var text = hit.text().strip();
            var row = ROW.matcher(text);
            if (hit.trust() != TrustLevel.OFFICIAL || !row.matches()) return Optional.empty();
            String location = java.util.Objects.toString(row.group("site"), "");
            if (site != null && !site.equals(location)) return Optional.empty();
            site = location;
            lines.put(row.group("name"), text.substring(0, text.length() - 1) + "[" + entry.getKey() + "]。");
        }
        if (!lines.containsKey(ask.group(1)) || !lines.containsKey(ask.group(2))) return Optional.empty();
        String answer = lines.get(ask.group(1)) + lines.get(ask.group(2));
        return Optional.of(new AnswerDraft.Answered(answer, evidence));
    }
}
