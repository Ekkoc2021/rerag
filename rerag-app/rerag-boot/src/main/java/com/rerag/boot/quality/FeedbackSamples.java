package com.rerag.boot.quality;

import com.rerag.boot.api.FeedbackSnapshot.*;
import com.rerag.boot.quality.Quality.Example;
import com.rerag.service.observ.PiiRedactor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

import static com.rerag.boot.quality.QualityStore.require;
import static org.springframework.http.HttpStatus.*;

/** Signals orient a reviewer. Only an explicit, checked annotation supplies supervision. */
public final class FeedbackSamples {
    private FeedbackSamples() {}

    public enum Cause { RETRIEVAL, RANKING, CITATION, GENERATION, REFUSAL, STALE, INTENT, SERVICE, OK, OTHER }
    public enum Format { SFT, DPO, EMBEDDING, RERANKER, REGRESSION }
    public record Hint(Cause cause, String reason, String action) {}
    public record Mark(@NotBlank @Size(max=256) String chunk, @Positive long version,
                       @NotNull @Size(max=500) String phrase, boolean relevant) {}
    public record Label(@NotBlank String id, @NotNull Instant updated, @PositiveOrZero int previous,
                        @NotNull Cause cause, @NotBlank @Size(max=600) String analysis,
                        @NotBlank @Size(max=2000) String question, @NotNull @Size(max=2000) String answer,
                        @Pattern(regexp="NO_EVIDENCE|CONFLICT|OUT_OF_SCOPE") String refuse,
                        @NotNull @Size(max=20) List<@NotBlank @Size(max=120) String> terms,
                        @NotNull @Size(max=20) List<@NotNull @Valid Mark> marks,
                        boolean pair, @AssertTrue boolean reviewed) {}
    public record Sample(String trace, Instant updated, int revision, Example example, String rejected,
                         List<String> positive, List<String> negative) {}
    public record Item(String id, Instant updated, String question, String outcome, String refusal, boolean cached,
                       boolean degraded, long ms, Map<String,String> dimensions, Set<String> spaces, String asOf,
                       boolean positive, String reason, String note, String suggestion, boolean reuse,
                       Replay replay, List<Passage> supplement, int revision, Label label, Hint hint) {}

    public static Hint diagnose(boolean positive, String reason, String refusal, boolean degraded, boolean cached,
                                Replay snapshot) {
        if (positive) return new Hint(Cause.OK,"用户认可本次回复，仍未核对事实","逐项核查答案和出处后再标为正样本");
        if (degraded) return new Hint(Cause.SERVICE,"作答时发生降级","先查模型、向量服务和延时，再判断内容");
        if ("OUTDATED".equals(reason)) return new Hint(Cause.STALE,"用户指出时效问题","核对原生效时间和当前文档版本");
        if ("INTENT".equals(reason)) return new Hint(Cause.INTENT,"用户认为意图有误","对比原问题、独立改写和实际检索词");
        if (snapshot == null) return new Hint(Cause.OTHER,"历史记录缺少作答快照","不能还原原始排序，请独立核实");
        if (cached) return new Hint(Cause.OTHER,"命中缓存，未执行实时检索","检查缓存版本、原回答和引用");
        if (snapshot.searches().stream().allMatch(s -> s.hits().isEmpty()))
            return new Hint(Cause.RETRIEVAL,"未观察到有效召回","检查权限、时间、切块、扩展查询和索引");
        if (refusal != null) return new Hint(Cause.REFUSAL,"召回非空但拒答 · " + refusal,"先判断证据是否充分，区分正确拒答和校验误拒");
        if (snapshot.citations().isEmpty() || "CITATION".equals(reason))
            return new Hint(Cause.CITATION,"缺少引用或用户质疑出处","核对引用是否真正支持结论");
        if ("PARTIAL".equals(reason)) return new Hint(Cause.RANKING,"用户反馈信息不完整，已召回证据","核对相关段落是否排在靠后位置，避免把无关段落误标为正例");
        return new Hint(Cause.GENERATION,"已召回且有引用，仍收到差评","核对原文与数值，必要时改判为召回或排序问题");
    }

    static String key(String chunk, long version) { return chunk + "@" + version; }

    static Map<String,Passage> passages(Item item) {
        Map<String,Passage> result = new LinkedHashMap<>();
        if (item.replay()!=null) {
            item.replay().searches().forEach(s -> s.hits().forEach(p -> result.put(key(p.chunk(),p.version()),p)));
            item.replay().citations().forEach(p -> result.put(key(p.chunk(),p.version()),p));
        }
        item.supplement().forEach(p -> result.put(key(p.chunk(),p.version()),p));
        return result;
    }

    static String safe(String value) {
        String trimmed = value.strip();
        require(PiiRedactor.redact(trimmed).equals(trimmed)
                && !trimmed.matches("(?is).*(bearer\\s+|sk-[a-z0-9_-]{12,}|[a-f0-9]{64}).*"), BAD_REQUEST);
        return trimmed;
    }

    static Sample verify(Item item, Label label) {
        require(item.reuse() && label.reviewed(), FORBIDDEN);
        require(item.updated().equals(label.updated()) && item.revision()==label.previous(), CONFLICT);
        String question = safe(label.question());
        String answer = safe(label.answer());
        safe(label.analysis());
        item.dimensions().forEach((name,value)->{safe(name);safe(value);});
        var evidence = new LinkedHashMap<String,String>();
        var versions = new LinkedHashMap<String,Long>();
        var positive = new ArrayList<String>();
        var negative = new ArrayList<String>();
        var pool = passages(item);
        var seen = new HashSet<String>();
        for (var mark : label.marks()) {
            var id = key(mark.chunk(),mark.version());
            var hit = pool.get(id);
            require(hit != null && seen.add(id),BAD_REQUEST);
            var text = safe(hit.text());
            require(!text.isBlank(),BAD_REQUEST);
            if (mark.relevant()) {
                var doc = hit.chunk().split(":",2)[0];
                var phrase = safe(mark.phrase());
                require(phrase.length()>=4 && text.contains(phrase) && !evidence.containsKey(doc),BAD_REQUEST);
                evidence.put(doc,phrase);
                versions.put(doc,hit.version());
                positive.add(text);
            } else {
                require(mark.phrase().isBlank(), BAD_REQUEST);
                negative.add(text);
            }
        }
        require(Collections.disjoint(positive,negative) && evidence.size()<=12,BAD_REQUEST);
        var terms = label.terms().stream().map(FeedbackSamples::safe).distinct().toList();
        if (label.refuse()==null) {
            require(!answer.isBlank() && !positive.isEmpty() && !terms.isEmpty()
                    && terms.stream().allMatch(answer::contains),BAD_REQUEST);
        } else {
            require(answer.isBlank() && label.marks().isEmpty() && terms.isEmpty() && !label.pair(),BAD_REQUEST);
        }
        String rejected = "";
        if (label.pair()) {
            require(!item.positive() && item.replay()!=null && question.equals(item.question().strip()),BAD_REQUEST);
            rejected = safe(item.replay().answer());
            require(!rejected.isBlank() && !answer.equals(rejected),BAD_REQUEST);
        }
        var example = new Example("fb_" + item.id(),question,answer,label.refuse(),evidence,versions,terms,
                item.spaces(),item.dimensions(),item.asOf(),"人工复核 · "+label.cause(),Map.of());
        QualityController.validateLabel(example);
        return new Sample(item.id(),item.updated(),item.revision()+1,example,rejected,positive,negative);
    }

    static List<Object> rows(List<Sample> samples, Format format) {
        var rows = new ArrayList<Object>();
        for (var sample : samples) {
            var e = sample.example();
            if (format==Format.REGRESSION) { rows.add(e); continue; }
            if (e.refuse()!=null) continue;
            switch (format) {
                case SFT -> rows.add(Map.of("messages",List.of(
                        Map.of("role","user","content",e.question()),Map.of("role","assistant","content",e.answer()))));
                case DPO -> {
                    if (!sample.rejected().isBlank()) rows.add(Map.of("prompt",e.question(),
                            "chosen",e.answer(),"rejected",sample.rejected()));
                }
                case EMBEDDING -> {
                    if (!sample.negative().isEmpty()) rows.add(Map.of("query",e.question(),
                            "pos",sample.positive(),"neg",sample.negative()));
                }
                case RERANKER -> {
                    if (sample.negative().isEmpty()) continue;
                    for (var p : sample.positive()) rows.add(Map.of("query",e.question(),"passage",p,"label",1));
                    for (var n : sample.negative()) rows.add(Map.of("query",e.question(),"passage",n,"label",0));
                }
                default -> throw new IllegalArgumentException();
            }
        }
        return rows;
    }
}
