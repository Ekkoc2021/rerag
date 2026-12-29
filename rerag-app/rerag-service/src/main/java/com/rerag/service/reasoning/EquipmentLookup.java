package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.TrustLevel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exact, forward-only lookups over a complete, small inventory. The schema specifies allowed
 * relations, not entity names. Free prose, reverse edges and approximate labels never form proofs.
 */
public final class EquipmentLookup {
    private static final String LABEL = "([\\p{IsHan}A-Za-z0-9-]{2,48})";
    private static final Pattern TRIPLE = Pattern.compile(
            LABEL + "\\h*\\|\\h*(配备|设备型号|维护团队|驻地)\\h*\\|\\h*" + LABEL);
    private static final Pattern PAIR = Pattern.compile(
            "(?:概括|请问)?" + LABEL + "(?:和|与|、)" + LABEL + "分别配备(?:的)?(投影仪|设备)(?:名称|是什么|叫什么)?");
    private static final Pattern QUESTION = Pattern.compile(
            "(.{2,60}?)的(投影仪|设备)?(?:由)?(哪个维护团队|维护团队|维护小组|设备型号|型号|什么型号|驻地)"
            + "(?:负责|是哪个|是什么|叫什么|在哪里|在哪)?(?:[，,]?驻地(?:在哪|在哪里)?)?");
    private static final Pattern MODEL = Pattern.compile("(.{2,48}?)的(投影仪|设备)(?:是|对应)(?:什么|哪个)型号");

    private EquipmentLookup() {}

    private record Intent(List<String> subjects, String relation, String equipment) {}
    private record Edge(String from, String relation, String to, EvidenceHit hit) {}
    private record Anchor(String name, String equipment) {}

    private static Optional<Intent> parse(String raw) {
        if (raw.length() > 128) return Optional.empty();
        String q = raw.strip().replaceFirst("[？?。]$", "");
        var pair = PAIR.matcher(q);
        if (pair.matches() && !pair.group(1).equals(pair.group(2))) {
            return Optional.of(new Intent(List.of(pair.group(1), pair.group(2)), "配备", pair.group(3)));
        }
        var model = MODEL.matcher(q);
        if (model.matches()) {
            return Optional.of(new Intent(List.of(model.group(1)), "设备型号", model.group(2)));
        }
        var match = QUESTION.matcher(q);
        if (!match.matches()) return Optional.empty();
        String field = match.group(3);
        String target = q.endsWith("驻地") || q.endsWith("驻地在哪") || q.endsWith("驻地在哪里")
                ? "驻地" : field.contains("型号") ? "设备型号" : field;
        if (target.contains("维护")) target = "维护团队";
        return Optional.of(new Intent(List.of(match.group(1)), target, match.group(2)));
    }

    public static boolean supports(ReasoningRequest request) {
        var scope = request.scope();
        return scope.grantedSpaces().size() == 1 && !scope.courseOnly() && !scope.dimensions().isEmpty()
                && parse(request.question()).isPresent();
    }

    /** Complete scoped hits come from ES. A graph caller must additionally check every used edge. */
    public static List<EvidenceHit> select(ReasoningRequest request, List<EvidenceHit> inventory,
                                           String factDimension) {
        if (!supports(request) || inventory.isEmpty() || inventory.size() > 64) return List.of();
        var scope = request.scope();
        if (!inventory.stream().allMatch(h -> EvidenceApplicability.appliesToScope(h, scope))
                || ConflictDetector.findConflict(inventory, scope).isPresent()) return List.of();
        var edges = new ArrayList<Edge>();
        var other = new ArrayList<String>();
        for (var hit : inventory) {
            if (hit.trust() != TrustLevel.OFFICIAL) continue;
            // A topic may identify different facts. Never silently join across an omitted
            // location, tenant subdivision or any other unbound dimension.
            if (hit.dimensions().keySet().stream()
                    .anyMatch(k -> !scope.dimensions().containsKey(k) && !k.equals(factDimension))) {
                return List.of();
            }
            var m = TRIPLE.matcher(hit.text().strip());
            if (m.matches()) {
                edges.add(new Edge(m.group(1), m.group(2), m.group(3), hit));
            } else {
                other.add(hit.text());
            }
        }
        var intent = parse(request.question()).orElseThrow();
        var selected = new LinkedHashSet<EvidenceHit>();
        for (String subject : intent.subjects()) {
            var anchor = resolve(subject, intent, edges);
            if (anchor.isEmpty()) return List.of();
            var path = follow(anchor.get(), intent.relation(), edges, other);
            if (path.isEmpty()) return List.of();
            selected.addAll(path);
        }
        return List.copyOf(selected);
    }

    /** Prefer no shortcut over guessing whether a compound is itself a registered name. */
    private static Optional<Anchor> resolve(String raw, Intent intent, List<Edge> edges) {
        var candidates = new ArrayList<Anchor>();
        candidates.add(new Anchor(raw, intent.equipment()));
        if (raw.endsWith("配备") && intent.equipment() != null) {
            candidates.add(new Anchor(raw.substring(0, raw.length() - 2), intent.equipment()));
        } else if (raw.endsWith("型设备") && intent.equipment() == null) {
            candidates.add(new Anchor(raw.substring(0, raw.length() - 2), null));
        } else if (raw.endsWith("投影仪") && intent.equipment() == null) {
            String room = raw.substring(0, raw.length() - 3);
            if (room.matches(".+(厅|馆|室|楼|场)")) candidates.add(new Anchor(room, "投影仪"));
        }
        var matches = candidates.stream().filter(a -> edges.stream().anyMatch(e ->
                e.from().equals(a.name()) || e.to().equals(a.name()))).toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    private static List<EvidenceHit> follow(Anchor start, String target, List<Edge> edges, List<String> other) {
        String current = start.name();
        Set<String> seen = new HashSet<>();
        List<EvidenceHit> path = new ArrayList<>();
        String previous = "";
        while (path.size() < 3 && seen.add(current)) {
            String name = current;
            var outgoing = edges.stream().filter(e -> e.from().equals(name)).toList();
            if (outgoing.size() != 1) return List.of();
            Edge next = outgoing.getFirst();
            if (seen.contains(next.to()) || !allowedStep(previous, next.relation())) return List.of();
            if (path.isEmpty() && start.equipment() != null && !next.relation().equals("配备")) return List.of();
            if (next.relation().equals("配备") && "投影仪".equals(start.equipment())
                    && !next.to().endsWith("投影仪")) return List.of();
            if (other.stream().anyMatch(text -> text.contains(name)
                    && (text.contains("|") || text.contains(next.relation())))) return List.of();
            path.add(next.hit());
            if (next.relation().equals(target)) return List.copyOf(path);
            previous = next.relation();
            current = next.to();
        }
        return List.of();
    }

    private static boolean allowedStep(String previous, String relation) {
        return switch (previous) {
            case "" -> true; // TRIPLE has already restricted the predicate vocabulary.
            case "配备" -> relation.equals("设备型号") || relation.equals("维护团队");
            case "设备型号" -> relation.equals("维护团队");
            case "维护团队" -> relation.equals("驻地");
            default -> false;
        };
    }

    /** Use the regular scope, conflict, citation and numeric gates even for extractive answers. */
    public static ReasoningGraph.Inspection inspect(ReasoningRequest request, List<EvidenceHit> path) {
        var scope = request.scope();
        var criteria = new EvidenceQuery.Request(request.question(), scope.dimensions(), scope.asOf(), 5);
        return new ReasoningGraph(
                (question, ignored, gaps) -> List.of(new SubQuestion("equipment", question, criteria)),
                (sub, hits) -> new Assessment.Sufficient(hits),
                ignored -> path, (question, eligible) -> render(eligible)).inspect(request);
    }

    private static AnswerDraft render(List<EvidenceHit> evidence) {
        var numbers = EvidenceNumbering.number(evidence);
        var text = new StringBuilder();
        for (var hit : evidence) {
            var m = TRIPLE.matcher(hit.text().strip());
            if (!m.matches()) return new AnswerDraft.Refused("Missing explicit relation");
            String id = numbers.entrySet().stream().filter(e -> e.getValue().equals(hit))
                    .findFirst().orElseThrow().getKey();
            text.append(m.group(1));
            if ("配备".equals(m.group(2))) text.append("配备");
            else text.append("的").append(m.group(2)).append("是");
            text.append(m.group(3)).append('[').append(id).append("]。");
        }
        return new AnswerDraft.Answered(text.toString(), evidence);
    }
}
