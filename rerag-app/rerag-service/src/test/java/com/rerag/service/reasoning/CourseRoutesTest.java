package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class CourseRoutesTest {
    private final RequestScope scope = new RequestScope(Map.of(), Instant.EPOCH, Set.of("course"));

    private EvidenceHit hit(String doc, String text) {
        return new EvidenceHit(doc + ":item", 1, "chapter#L1-L2", text, Map.of(),
                null, null, TrustLevel.OFFICIAL);
    }

    private SubQuestion plan(String name, RequestScope requestScope) {
        var stub = new StubChatModel("""
            {"subQuestions":[{"id":"one","text":"topic","searchQuestion":"topic","documentId":"%s"}]}
            """.formatted(name));
        var planner = new LlmQueryPlanner(ChatClient.builder(stub.model()).build(), "intro Overview");
        return planner.plan("topic",requestScope,List.of()).getFirst();
    }

    @Test void onlyKnownSourcesInCourseSpaceAreEligibleForRouting() {
        assertThat(plan("intro",scope).documentId()).isEqualTo("intro");
        assertThat(plan("missing",scope).documentId()).isNull();
        assertThat(plan("intro",new RequestScope(Map.of(),Instant.EPOCH,Set.of("retail"))).documentId()).isNull();
        assertThatThrownBy(() -> new EvidenceQuery(plan("intro",scope).criteria(),Set.of("course"),"*"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void preservesTheOriginalSingleIntentButAllowsGapRewrites() {
        String response = """
                {"subQuestions":[{"id":"one","text":"reworded","searchQuestion":"new","documentId":"intro"}]}
                """;
        var stub = new StubChatModel(response, response);
        var planner = new LlmQueryPlanner(ChatClient.builder(stub.model()).build(), "intro Overview");
        var first = planner.plan("original", scope, List.of()).getFirst();
        assertThat(first.text()).isEqualTo("original");
        assertThat(first.criteria().question()).isEqualTo("original");
        var second = planner.plan("original", scope, List.of(first.criteria())).getFirst();
        assertThat(second.criteria().question()).isEqualTo("new");
    }

    @Test void curriculumAcceptanceIsSeparateFromDesignAndSampleCode() {
        String result = """
                {"subQuestions":[
                  {"id":"a","text":"课程验收要求","searchQuestion":"要求","documentId":"proposal"},
                  {"id":"b","text":"示例实现","searchQuestion":"Java","documentId":"example"}]}
                """;
        var client = ChatClient.builder(new StubChatModel(result,result,result).model()).build();
        String outline = "proposal Design\nterms [acceptance] Targets\nexample Java";
        var planner = new LlmQueryPlanner(client, outline);
        assertThat(planner.plan("课程要求和示例各是多少？", scope, List.of()))
                .extracting(SubQuestion::documentId).containsExactly("terms","example");
        assertThat(planner.plan("第4章的验收建议和示例", scope, List.of()))
                .extracting(SubQuestion::documentId).containsExactly("proposal","example");
        assertThat(planner.plan("课程验收", new RequestScope(Map.of(),Instant.EPOCH,Set.of("retail")), List.of()))
                .allMatch(s -> s.documentId() == null);
        assertThatThrownBy(() -> new LlmQueryPlanner(client, outline + "\nmore [acceptance] Other"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void courseMetricQualificationIsDistinctFromParenthesizedUnits() {
        var evidence = List.of(hit("intro","阈值为 0.83（具体以实际数据为准）。"));
        assertThat(AnswerVerifier.verify("阈值为 0.83[e1]。",evidence,evidence,true).violation()).isEmpty();
        assertThat(AnswerVerifier.verify("阈值为 0.83[e1]。",evidence,evidence).verified()).isFalse();
        assertThat(AnswerVerifier.verify("阈值为 0.82[e1]。",evidence,evidence,true).verified()).isFalse();
        var unit = List.of(hit("intro","耗时 0.83（秒）。"));
        assertThat(AnswerVerifier.verify("耗时 0.83[e1]。",unit,unit,true).verified()).isFalse();
    }

    @Test void configurationAnswerRequiresAnActualAssignment() {
        String question = "配置中的策略字符串是什么？";
        assertThat(CourseConfigValue.requested(question)).isTrue();
        var cited = List.of(hit("design","  recoveryPolicy: \"try_again\" # only once"));
        assertThat(CourseConfigValue.supported("recoveryPolicy: try_again[e1]。",cited)).isTrue();
        assertThat(CourseConfigValue.supported("recoveryPolicy: fast[e1]。",cited)).isFalse();
        assertThat(CourseConfigValue.supported("name: try_again[e1]。",cited)).isFalse();
        assertThat(CourseConfigValue.supported("recoveryPolicy: try_again[e1]。",
                List.of(hit("java","registry.put(\"try_again\", resolver);")))).isFalse();
        var graph = new ReasoningGraph((q,s,extra)->List.of(plan("intro",s)),
                (sub,hits)->new Assessment.Sufficient(hits),
                q->List.of(hit("intro","registry.put(\"fast\", resolver);")),
                (q,hits)->new AnswerDraft.Answered("策略名称 fast[e1]。",hits));
        assertThat(graph.inspect(new ReasoningRequest(question,scope)).result().outcome())
                .isEqualTo(ReasoningOutcome.REFUSED);
    }

    @Test void categoryCountsCannotBorrowAnotherLabel() {
        var source = List.of(hit("design","3 推理型 + 7 开放型，窗口 20 重叠。"));
        for (String claim : List.of("3 推理型","7 开放型","20 重叠")) {
            assertThat(AnswerVerifier.verify(claim + "[e1]。",source,source,true).violation()).isEmpty();
            assertThat(AnswerVerifier.verify(claim + "[e1]。",source,source).verified()).isFalse();
        }
        for (String claim : List.of("7 推理型","3 开放型","2 重叠","20 轮")) {
            assertThat(AnswerVerifier.verify(claim + "[e1]。",source,source,true).verified()).isFalse();
        }
    }

    @Test void exactDocumentBoundaryAndDiagnosis() {
        EvidenceHit wanted = hit("intro", "最多 8 轮。");
        EvidenceHit wrong = hit("intro2", "最多 7 轮。");
        var graph = new ReasoningGraph((q,s,extra)->List.of(plan("intro",s)),
                (sub,hits)->new Assessment.Sufficient(hits),
                q->List.of(wrong,wanted),
                (q,hits)->new AnswerDraft.Answered("最多 8 轮[e1]。",hits));
        var run = graph.inspect(new ReasoningRequest("最多几轮？",scope));
        assertThat(run.candidates().get("one")).containsExactly("intro:item@1");
        assertThat(run.result().outcome()).isEqualTo(ReasoningOutcome.ANSWER_READY);
        assertThat(run.result().citations()).containsExactly(wanted);
    }

    @Test void technicalUnitsAreMatchedExactly() {
        var evidence = List.of(hit("intro", "默认 500 字符，最多 8 轮。"));
        assertThat(AnswerVerifier.verify("默认 500 字符，最多 8 轮[e1]。",evidence,evidence,true).verified()).isTrue();
        for (String claim : List.of("500 轮","8 字符","8 元","500 GEL","9 轮","501 字符")) {
            assertThat(AnswerVerifier.verify(claim + "[e1]。",evidence,evidence,true).verified()).isFalse();
        }
    }

    @Test void courseSyntaxDoesNotRelaxBusinessValidation() {
        var course = List.of(hit("intro", "BM25 检索。默认 8 轮。调用 cut(0, 230) 和 rank(q, 0.9, 0.6)"));
        for (String text : List.of("采用 BM25", "轮数为 8 轮", "结束位置为 230", "阈值为 0.9")) {
            assertThat(AnswerVerifier.verify(text + "[e1]。", course, course, true).violation())
                    .as(text).isEmpty();
            assertThat(AnswerVerifier.verify(text + "[e1]。", course, course).verified()).isFalse();
        }
        for (String text : List.of("轮数为 8", "采用 BM26", "数量为 25", "结束位置为 230 条",
                "轮数为八轮", "阈值为 0.5", "阈值为 0.9, 0.6")) {
            assertThat(AnswerVerifier.verify(text + "[e1]。", course, course, true).verified())
                    .as(text).isFalse();
        }
        var price = List.of(hit("intro", "价格为 1, 200 GEL"));
        assertThat(AnswerVerifier.verify("价格为 200 GEL[e1]。", price, price, true).verified()).isFalse();
    }

    @Test void courseLiteralsRequireTheSameArgumentsOrdinalOrRangeInThisCitation() {
        var evidence = List.of(hit("a", "第 1 次尝试，用 cut(0, 150) 截断。共 4-6 行。"),
                hit("b", "第 3 次调用 cut(0, 300)"));
        for (String text : List.of("第一次尝试", "调用 cut(0, 150)", "共 4-6行")) {
            assertThat(AnswerVerifier.verify(text + "[e1]。", evidence, evidence, true).verified())
                    .as(text).isTrue();
        }
        for (String text : List.of("第三次尝试", "尝试一次", "调用 cut(0, 300)", "调用 paste(0, 150)",
                "共 4-8 行", "共 4-6行，收费 10 元", "调用 cut(0, 150)，另加 100 GEL")) {
            assertThat(AnswerVerifier.verify(text + "[e1]。", evidence, evidence, true).verified())
                    .as(text).isFalse();
        }
    }

    @Test void courseGeneratorBindsEachFactAndRetriesOnlyOnce() {
        var stub = new StubChatModel("""
                {"refused":false,"claims":[{"text":"上限为 7 轮","evidenceIds":["e1"]}]}
                """, """
                {"refused":false,"claims":[{"text":"上限为 8 轮","evidenceIds":["e1"]},
                {"text":"最多 13 条","evidenceIds":["e2"]}]}
                """);
        var generator = new LlmAnswerGenerator(ChatClient.builder(stub.model()).build());
        var evidence = List.of(hit("intro", "上限 8 轮。"), hit("more", "最多 13 条。"));
        var draft = (AnswerDraft.Answered) generator.generate("内容", evidence, scope);
        assertThat(draft.text()).isEqualTo("上限为 8 轮[e1]。最多 13 条[e2]。");
        assertThat(draft.citedEvidence()).containsExactlyElementsOf(evidence);
        assertThat(stub.prompts()).hasSize(2);
    }

    @Test void rejectsUnknownSourcesAndInlineReferences() {
        for (String claim : List.of("""
                {"text":"不能借用［Ｅ２］","evidenceIds":["e1"]}
                """, """
                {"text":"引用不存在","evidenceIds":["e2"]}
                """, """
                {"text":"无来源","evidenceIds":[]}
                """)) {
            var stub = new StubChatModel("{\"refused\":false,\"claims\":[" + claim + "]}");
            var generator = new LlmAnswerGenerator(ChatClient.builder(stub.model()).build());
            assertThatThrownBy(() -> generator.generate("内容", List.of(hit("intro", "例子")), scope))
                    .isInstanceOf(LlmResponseException.class);
        }
    }

    @Test void businessAnswerReceivesAsOfAsContextButCannotBorrowItAsEvidence() {
        var stub = new StubChatModel("""
                {"refused":false,"answer":"当时为 25 GEL[e1]。","evidenceIds":["e1"]}
                """);
        var at = Instant.parse("2026-04-30T23:59:59Z");
        var business = new RequestScope(Map.of(), at, Set.of("retail"));
        var generator = new LlmAnswerGenerator(ChatClient.builder(stub.model()).build());
        var evidence = List.of(hit("history", "历史资费 25 GEL。"));
        generator.generate("按该时点的价格？", evidence, business);
        assertThat(stub.prompts()).singleElement().satisfies(p ->
                assertThat(p.getContents()).contains(at.toString()).doesNotContain("history:item"));
        assertThat(AnswerVerifier.verify("价格自 2026-04-30 起为 25 GEL[e1]。", evidence, evidence)
                .verified()).isFalse();
    }

    @Test void verificationDiagnosticsNeverContainRejectedDraft() {
        var graph = new ReasoningGraph((q,s,extra)->List.of(plan("intro",s)),
                (sub,hits)->new Assessment.Sufficient(hits), q->List.of(hit("intro","价格 9 GEL")),
                (q,hits)->new AnswerDraft.Answered("价格 12 GEL[e1]。",hits));
        var run = graph.inspect(new ReasoningRequest("价格？",scope));
        assertThat(run.result().refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(run.verification()).isEqualTo("VALUE_OR_UNIT");
        assertThat(run.eligible()).containsExactly("intro:item@1");
        assertThat(run.result().citations()).isEmpty();
    }
}
