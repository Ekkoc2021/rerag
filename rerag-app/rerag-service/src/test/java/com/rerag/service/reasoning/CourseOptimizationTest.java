package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.reasoning.prompt.AssessorPrompts;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class CourseOptimizationTest {
    private static final String OUTLINE = """
            plan Stage 6 设计，架构篇
            example Stage 6 Java 实战，配置和示例
            other Stage 8 设计，高级架构篇
            """;
    private final RequestScope scope = new RequestScope(Map.of(), Instant.EPOCH, Set.of("course"));

    @Test void uniqueSourceShortcutsOnlyTheFirstPlan() {
        var stub = new StubChatModel("""
                {"subQuestions":[{"id":"a","text":"补查","searchQuestion":"新关键词","documentId":"plan"}]}
                """);
        var planner = new LlmQueryPlanner(ChatClient.builder(stub.model()).build(), OUTLINE);
        String question = "Stage 6 的 YAML 字段和值是什么？";
        var direct = planner.plan(question, scope, List.of()).getFirst();
        assertThat(stub.prompts()).isEmpty();
        assertThat(direct.documentId()).isEqualTo("example");
        assertThat(direct.criteria()).isEqualTo(new EvidenceQuery.Request(question, Map.of(), Instant.EPOCH, 8));
        assertThat(planner.plan(question, scope, List.of(direct.criteria())).getFirst().criteria().question())
                .isEqualTo("新关键词");
        assertThat(stub.prompts()).hasSize(1);
    }

    @Test void longestTitleWinsButAmbiguousAndMixedSourcesDelegate() {
        var router = new CourseRouter(OUTLINE);
        assertThat(router.direct("根据高级架构篇，解释路由", scope).orElseThrow().documentId()).isEqualTo("other");
        assertThat(router.direct("第六阶段设计与 Java 实战有哪些限制？", scope)).isEmpty();
        assertThat(router.direct("Stage 6 和 Stage 8 的 YAML", scope)).isEmpty();
        assertThat(router.direct("实战六中如何写配置？", scope).orElseThrow().documentId()).isEqualTo("example");
        assertThat(router.direct("架构篇", new RequestScope(Map.of(), Instant.EPOCH, Set.of("course","retail"))))
                .isEmpty();
        assertThat(new CourseRouter(OUTLINE + "more Stage 6 案例配置").direct("Stage 6 YAML", scope)).isEmpty();
    }

    @Test void explicitImplementationTopicMustUniquelyMatchTheOutline() {
        String question = "Java 分布式锁默认用什么组件，生产如何配置？";
        String outline = OUTLINE + "worker Stage 9 Java 实战，任务队列与分布式锁";
        assertThat(new CourseRouter(outline).direct(question,scope).orElseThrow().documentId()).isEqualTo("worker");
        assertThat(new CourseRouter(outline + "\notherWorker Stage 7 Java 实战，分布式锁")
                .direct(question,scope)).isEmpty();
        assertThat(new CourseRouter(outline).direct("分布式锁有哪些实现？",scope)).isEmpty();
    }

    private static EvidenceHit hit(String id, String text) {
        return new EvidenceHit(id, 1, "source#L2", text, Map.of(), null, null, TrustLevel.OFFICIAL);
    }

    @Test void windowShorthandRequiresAnExactPairInTheCitedBody() {
        var evidence = List.of(hit("a:1","窗口 640 字符 / 32 重叠。"), hit("b:2", "32 重叠。"));
        assertThat(AnswerVerifier.verify("窗口 640 字符，重叠量为 32 字符[e1]。", evidence,evidence,true)
                .violation()).isEmpty();
        for (String claim : List.of("重叠 32 字符[e2]", "重叠 33 字符[e1]", "重叠 32 轮[e1]", "长度 32 字符[e1]")) {
            assertThat(AnswerVerifier.verify(claim, evidence,evidence,true).verified()).as(claim).isFalse();
        }
        assertThat(AnswerVerifier.verify("重叠 32 字符[e1]", evidence,evidence).verified()).isFalse();
    }

    @Test void inclusiveBoundMustMatchDirectionValueAndSource() {
        var evidence = List.of(hit("a:1","较高 (>= 0.75)"), hit("b:2","较低 (< 0.75)"));
        assertThat(AnswerVerifier.verify("较高为 0.75 及以上[e1]", evidence,evidence,true).verified()).isTrue();
        for (String claim : List.of("0.75 及以下[e1]", "0.75 及以上[e2]", "0.76 起[e1]", "0.75 元起[e1]")) {
            assertThat(AnswerVerifier.verify(claim, evidence,evidence,true).verified()).as(claim).isFalse();
        }
    }

    @Test void parameterCountNeedsTheNamedSubjectAndExactQuantity() {
        var hits = List.of(hit("book:a","执行次数由 `maxRuns` 参数控制，示例中设置为 4："));
        assertThat(AnswerVerifier.verify("最多执行 4 次[e1]",hits,hits,true).verified()).isTrue();
        for (var claim : List.of("最多连接 4 次", "最多执行 14 次", "执行 -4 次", "执行 0.4 次", "执行 4 轮")) {
            assertThat(AnswerVerifier.verify(claim + "[e1]",hits,hits,true).verified()).as(claim).isFalse();
        }
    }

    @Test void windowRepairCanOnlyReformatOneAlreadyCitedPair() {
        String question = "切块的长度和重叠量分别是多少？";
        var body = hit("a:1","默认 720 字符 / 47 重叠。");
        var eligible = Map.of("e1",body);
        var draft = new AnswerDraft.Answered("长度 720 字符，重叠为 47[e1]。", List.of(body));
        var repaired = CourseQuantities.window(question, draft, eligible).orElseThrow();
        assertThat(AnswerVerifier.verify(repaired.text(), List.of(body), List.of(body), true).verified()).isTrue();
        for (String claim : List.of("720 字符，重叠为 48", "47 字符，重叠为 720", "720 字符，重叠 47，最多 3 次")) {
            var wrong = new AnswerDraft.Answered(claim + "[e1]",List.of(body));
            assertThat(CourseQuantities.window(question, wrong, eligible)).isEmpty();
        }
        assertThat(CourseQuantities.window(question,draft,Map.of("e1",body,"e2",hit("a:2","900 字符 / 12 重叠。"))))
                .isEmpty();
        assertThat(CourseQuantities.window("为什么要设置窗口？",draft,eligible)).isEmpty();
    }

    @Test void malformedPeerCannotHideAGatewayOutage() {
        var failure = new ModelInvocationException("transport", new IllegalStateException());
        var node = new ReflectNode((sub, own) -> {
            if (sub.id().equals("a")) throw new LlmResponseException("broken");
            throw failure;
        }, true);
        assertThatThrownBy(() -> node.assess(List.of(sub("a"),sub("b")),Map.of(),scope)).isSameAs(failure);
    }

    @Test void yamlAssignmentRequiresKeyAndValueOnTheSameRealLine() {
        assertThat(CourseConfigValue.requested("YAML 中重试字段和值是什么？")).isTrue();
        var sources = List.of(hit("config:1","  retries: 4\n  timeout: 9\n# retries: 9"));
        assertThat(CourseConfigValue.supported("retries: 4[e1]。", sources)).isTrue();
        assertThat(CourseConfigValue.supported("retries: 9[e1]。", sources)).isFalse();
    }

    @Test void everySubquestionNeedsAtLeastOneOfItsOwnVerifiedCitations() {
        var a = hit("a:1","适用要求");
        var b = hit("b:1","实现限制");
        var c = hit("b:2","实现示例");
        List<Assessment> parts = List.of(new Assessment.Sufficient(List.of(a)), new Assessment.Sufficient(List.of(b,c)));
        assertThat(VerifyNode.coversEveryPart(List.of(a,c), parts)).isTrue();
        assertThat(VerifyNode.coversEveryPart(List.of(b,c), parts)).isFalse();
    }

    private SubQuestion sub(String key) {
        return new SubQuestion(key,key,new EvidenceQuery.Request(key, Map.of(), Instant.EPOCH, 5));
    }

    @Test void assessorPromptGroupsRelatedChunksWithoutSendingTheirHashes() {
        String prompt = AssessorPrompts.user(sub("a"), EvidenceNumbering.number(List.of(
                hit("d:hash1","主体"),hit("d:hash2","规定"),hit("e:hash3","其他"))));
        assertThat(prompt).contains("资料组：2").doesNotContain("hash");
        assertThat(prompt.split("资料组：1")).hasSize(3);
    }

    @Test void retryRepeatedBusinessCodeOnceWithoutRelaxingVerification() {
        var stub = new StubChatModel("""
                {"refused":false,"answer":"错误码 4567 表示库存不足，旧草稿[e1]。","evidenceIds":["e1"]}
                """, """
                {"refused":false,"answer":"该提示表示库存不足[e1]。","evidenceIds":["e1"]}
                """);
        var business = new RequestScope(Map.of(),Instant.EPOCH,Set.of("retail"));
        var generator = new LlmAnswerGenerator(ChatClient.builder(stub.model()).build());
        var sources = List.of(hit("faq:a","错误码 4567 表示库存不足。"));
        var reply = (AnswerDraft.Answered) generator.generate("提示 4567 的原因？",sources,business);
        assertThat(reply.text()).isEqualTo("该提示表示库存不足[e1]。");
        assertThat(stub.prompts()).hasSize(2);
        assertThat(stub.prompts().getLast().getContents()).doesNotContain("旧草稿");
        assertThat(AnswerVerifier.verify("库存还剩 4567 个[e1]。",sources,sources).verified()).isFalse();
    }

    @Test void unrelatedBusinessNumberDoesNotTriggerRetry() {
        var stub = new StubChatModel("""
                {"refused":false,"answer":"收费 4567 元[e1]。","evidenceIds":["e1"]}
                """);
        var generator = new LlmAnswerGenerator(ChatClient.builder(stub.model()).build());
        var sources = List.of(hit("faq:a","错误码 4567 表示库存不足。"));
        var request = new RequestScope(Map.of(),Instant.EPOCH,Set.of("retail"));
        var reply = (AnswerDraft.Answered) generator.generate("提示 14567 的费用？",sources,request);
        assertThat(stub.prompts()).hasSize(1);
        assertThat(AnswerVerifier.verify(reply.text(),sources,sources).verified()).isFalse();
    }

    @Test void twoChecksOverlapButNeverShareHitsOrReorderResults() {
        var both = new CountDownLatch(2);
        var node = new ReflectNode((sub, own) -> {
            both.countDown();
            try {
                assertThat(both.await(3, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            assertThat(own.getFirst().text()).isEqualTo(sub.text());
            return new Assessment.Sufficient(own);
        }, true);
        var a = hit("a:1","a");
        var b = hit("b:1","b");
        var parts = node.assess(List.of(sub("a"),sub("b")),Map.of("a",List.of(a),"b",List.of(b)),scope);
        assertThat(ReflectNode.eligibleEvidence(parts)).containsExactly(a,b);
    }

    @Test void parallelErrorsAreNotConvertedToMissingEvidence() {
        var failure = new ModelInvocationException("transport", new IllegalStateException());
        var node = new ReflectNode((sub, own) -> { throw failure; }, true);
        assertThatThrownBy(() -> node.assess(List.of(sub("a"),sub("b")),Map.of(),scope)).isSameAs(failure);
    }
}
