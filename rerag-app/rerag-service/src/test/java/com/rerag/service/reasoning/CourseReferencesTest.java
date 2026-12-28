package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex.Rankings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class CourseReferencesTest {
    private final EvidenceHit flow = hit("book:a", "修复顺序：先索引，再验证。");
    private final EvidenceHit table = hit("book:b", "决策: 修复顺序; 方案: 索引 → 验证; 理由: 方便检查");
    private final RequestScope course = new RequestScope(Map.of(), Instant.EPOCH, Set.of("course"));

    private static EvidenceHit hit(String id, String text) {
        return new EvidenceHit(id, 1, "guide#L1", text, Map.of(), null, null, TrustLevel.OFFICIAL);
    }

    @Test void attachesOnlyAnUnambiguousDefinitionOfTheClaim() {
        assertThat(CourseReferences.definition(flow, List.of(table), "先索引")).contains(table);
        assertThat(CourseReferences.definition(flow, List.of(table), "其他行为")).isEmpty();
        var reversed = hit("book:c", table.text().replace("索引 → 验证", "验证 → 索引"));
        assertThat(CourseReferences.includeDefinitions(List.of(flow), List.of(reversed))).containsExactly(flow);
        var another = hit("book:d", table.text());
        assertThat(CourseReferences.includeDefinitions(List.of(flow), List.of(table,another))).containsExactly(flow);
    }

    @Test void neverJoinsAcrossDocumentsVersionsOrApplicability() {
        var variants = List.of(hit("another:b",table.text()), hit("books:b",table.text()),
                new EvidenceHit("book:b", 2, "s", table.text(), Map.of(), null, null, table.trust()),
                new EvidenceHit("book:b", 1, "s", table.text(), Map.of("lang","zh"), null, null, table.trust()),
                new EvidenceHit("book:b", 1, "s", table.text(), Map.of(), Instant.EPOCH, null, table.trust()));
        for (var other : variants) {
            assertThat(CourseReferences.definition(flow, List.of(other), "先索引")).isEmpty();
        }
    }

    @Test void fileAndCountMustBothMatch() {
        var definition = hit("book:b", "`examples/check.jsonl` 包含 17 条样本。");
        var log = hit("book:a", "导入 check.jsonl (17 条)");
        assertThat(CourseReferences.missingFile(List.of(log))).contains("check.jsonl 包含多少条数据");
        assertThat(CourseReferences.missingFile(List.of(log,definition))).isEmpty();
        assertThat(CourseReferences.definition(log,List.of(definition),"共 17 条")).contains(definition);
        for (String wrong : List.of("other.jsonl (17 条)", "check.jsonl (117 条)", "check.jsonl (17 行)")) {
            assertThat(CourseReferences.definition(hit("book:a",wrong),List.of(definition),"共 17 条")).isEmpty();
        }
    }

    @Test void logWithPathCanCiteOnlyTheSameFileAndCountDefinition() {
        var log = hit("book:a", "导入数据集: tests/sample_set.json (13 条)\n运行中");
        var doc = hit("book:b", "`tests/sample_set.json` 包含 13 条评测数据");
        assertThat(CourseReferences.definition(log,List.of(doc),"加载数据集 13 条")).contains(doc);
        assertThat(CourseReferences.missingFile(List.of(log))).contains("sample_set.json 包含多少条数据");
    }

    @Test void fileLookupKeepsTheOriginalScopeAndCannotBringInOtherDocuments() {
        var log = hit("book:a", "导入数据集: tests/sample_set.json (13 条)");
        var doc = hit("book:b", "sample_set.json 包含 13 条样本");
        var unrelated = hit("other:x", doc.text());
        var queries = new ArrayList<EvidenceQuery>();
        var policy = new ExperimentPolicy(ExperimentPolicy.Strategy.RERAG, ExperimentPolicy.Expansion.NONE, query -> {
            queries.add(query);
            var hits = queries.size() == 1 ? List.of(log) : List.of(unrelated,doc);
            return new Rankings(hits,hits,hits,hits,true,"OK");
        }, unused -> { throw new AssertionError("No model rewrite expected"); });
        var scope = new RequestScope(Map.of(),Set.of(),Instant.EPOCH,Set.of("course"),Set.of("book@1"));
        var request = new EvidenceQuery.Request("示例规模",Map.of(),Instant.EPOCH,5);
        var plan = new SubQuestion("a","示例规模",request,"book");
        policy.answer(new ReasoningRequest("示例规模",scope), (q,s,g) -> List.of(plan),
                (sub,hits) -> new Assessment.Sufficient(hits),
                (q,hits) -> new AnswerDraft.Answered("共 13 条[e1]。",List.of(log)));
        assertThat(queries).hasSize(2).allSatisfy(query -> {
            assertThat(query.grantedSpaces()).isEqualTo(scope.grantedSpaces());
            assertThat(query.request().asOf()).isEqualTo(scope.asOf());
            assertThat(query.request().dimensions()).isEqualTo(scope.dimensions());
            assertThat(query.documentId()).isEqualTo("book");
        });
        assertThat(queries.getLast().request().question()).contains("sample_set.json").doesNotContain("13");
        assertThat(policy.firstRanking()).containsExactly(doc,log);
    }

    @Test void bothMethodSignaturesMustAgreeWithTheExplanation() {
        var explanation = hit("book:b", "通过 `take(9)` 和 `clip(0, 120)` 处理");
        var code = hit("book:a", "list.take(9).map(t -> t.clip(0, 120))");
        assertThat(CourseReferences.definition(code,List.of(explanation),"取 take(9)")).contains(explanation);
        assertThat(CourseReferences.definition(code,List.of(explanation),"取前 9 条")).contains(explanation);
        assertThat(CourseReferences.definition(code,List.of(explanation),"取前 99 条")).isEmpty();
        var other = hit("book:c", code.text().replace("120","122"));
        assertThat(CourseReferences.definition(other,List.of(explanation),"取 take(9)")).isEmpty();
    }

    @Test void assignmentAndParameterDescriptionHaveToAgree() {
        var code = hit("book:a", "launch(17); // maxJobs = 17");
        var definition = hit("book:b", "任务数由 `maxJobs` 参数控制，在样例中设置为 17：");
        assertThat(CourseReferences.definition(code,List.of(definition),"maxJobs 为 17")).contains(definition);
        assertThat(CourseReferences.definition(code,List.of(definition),"maxJobs 为 1")).isEmpty();
        assertThat(CourseReferences.definition(hit("book:a","// maxJobs = 171"),List.of(definition),null)).isEmpty();
    }

    @Test void reflectionAndGenerationBindTheDefinitionOnlyInCourseScope() {
        String choice = """
                {"verdict":"SUFFICIENT","evidenceIds":["e1"]}
                """;
        var stub = new StubChatModel(choice, choice, """
                {"refused":false,"claims":[{"text":"先索引","evidenceIds":["e1"]}]}
                """);
        var client = ChatClient.builder(stub.model()).build();
        var assessor = new LlmEvidenceAssessor(client);
        var sub = new SubQuestion("q","顺序",new EvidenceQuery.Request("顺序",Map.of(),Instant.EPOCH,5));
        var hits = List.of(flow,table);
        var mixed = new RequestScope(Map.of(), Instant.EPOCH, Set.of("retail","course"));
        assertThat(assessor.assess(sub,hits,mixed)).isEqualTo(new Assessment.Sufficient(List.of(flow)));
        assertThat(assessor.assess(sub,hits,course)).isEqualTo(new Assessment.Sufficient(hits));
        var draft = new LlmAnswerGenerator(client).generate("顺序",hits,course);
        assertThat(draft).isEqualTo(new AnswerDraft.Answered("先索引[e1][e2]。",hits));
    }
}
