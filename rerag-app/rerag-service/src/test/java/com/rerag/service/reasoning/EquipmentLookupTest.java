package com.rerag.service.reasoning;

import com.rerag.service.reasoning.testsupport.StubChatModel;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.client.ChatClient;

import static org.assertj.core.api.Assertions.assertThat;

class EquipmentLookupTest {
    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    private static final RequestScope SCOPE = new RequestScope(Map.of("site", "west"), NOW, Set.of("ops"));
    private static final EvidenceHit HALL = hit("hall", "彩虹馆 | 配备 | 金色投影仪");
    private static final EvidenceHit TYPE = hit("type", "金色投影仪 | 设备型号 | 秋水型");
    private static final EvidenceHit TEAM = hit("team", "秋水型 | 维护团队 | 海星组");
    private static final EvidenceHit BASE = hit("base", "海星组 | 驻地 | 科技楼");
    private static final EvidenceHit OTHER = hit("other", "流光馆 | 配备 | 木兰投影仪");
    private static final List<EvidenceHit> INVENTORY = List.of(TYPE, BASE, TEAM, OTHER, HALL,
            hit("second", "木兰投影仪 | 维护团队 | 清风组"));
    private static final ReasoningRequest OWNER = new ReasoningRequest("彩虹馆的投影仪由哪个维护团队负责？", SCOPE);

    private static EvidenceHit hit(String k, String text) {
        return new EvidenceHit(k + ":doc", 1, "L1", text, Map.of("site","west","topic",k),
                null, null, TrustLevel.OFFICIAL);
    }

    private static List<EvidenceHit> select(ReasoningRequest request, List<EvidenceHit> hits) {
        return EquipmentLookup.select(request, hits, "topic");
    }

    @Test void refusesAmbiguousNamesAndCrossSiteJoins() {
        var compound = new ReasoningRequest("彩虹馆投影仪的维护团队是哪个？", SCOPE);
        assertThat(select(compound, List.of(HALL, TYPE, TEAM,
                hit("another", "彩虹馆投影仪 | 维护团队 | 新星组")))).isEmpty();
        var sameSiteOtherBuilding = new EvidenceHit("east", 1, "L1", TYPE.text(),
                Map.of("site","west","building","annex"), null, null, TrustLevel.OFFICIAL);
        assertThat(select(OWNER, List.of(HALL, sameSiteOtherBuilding, TEAM))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "彩虹馆的投影仪由哪个维护团队负责？,3,海星组",
            "金色投影仪的维护团队驻地在哪里？,3,科技楼",
            "流光馆的投影仪维护团队是哪个？,2,清风组",
            "彩虹馆的投影仪是什么型号？,2,秋水型",
            "彩虹馆配备的投影仪是什么型号？,2,秋水型",
            "流光馆投影仪的维护团队是哪个？,2,清风组",
            "秋水型设备的维护团队叫什么，驻地在哪？,2,科技楼",
            "概括彩虹馆和流光馆分别配备的投影仪名称。,2,木兰投影仪"
    })
    void allHopsMustSurviveNormalVerification(String q, int expected, String term) {
        var request = new ReasoningRequest(q, SCOPE);
        var path = select(request, INVENTORY);
        assertThat(path).hasSize(expected);
        var verified = EquipmentLookup.inspect(request, path).result();
        assertThat(verified.answer()).contains(term);
        assertThat(verified.citations()).containsExactlyInAnyOrderElementsOf(path);
    }

    @Test void refusesToInferAUniqueChainFromAmbiguousOrIncompleteEdges() {
        for (var extra : List.of(
                hit("otherOwner", "秋水型 | 维护团队 | 晚霞组"),
                hit("text", "秋水型的维护团队已调整。"),
                hit("reverse", "金色投影仪 | 设备型号 | 彩虹馆"),
                hit("negative", "秋水型 | 不属于 | 海星组"))) {
            assertThat(select(OWNER, List.of(HALL, TYPE, TEAM, extra))).isEmpty();
        }
        assertThat(select(OWNER, List.of(HALL, TEAM))).isEmpty();
        assertThat(select(OWNER, java.util.Collections.nCopies(65, HALL))).isEmpty();
    }

    @Test void deniesCrossScopeExpiredOrExperienceOnlyBridge() {
        for (var bad : List.of(
                new EvidenceHit("old", 1, "L1", TYPE.text(), TYPE.dimensions(), null, NOW, TrustLevel.OFFICIAL),
                new EvidenceHit("note", 1, "L1", TYPE.text(), TYPE.dimensions(), null, null, TrustLevel.EXPERIENCE),
                hit("wrong", "其他投影仪 | 设备型号 | 秋水型"),
                new EvidenceHit("east", 1, "L1", TYPE.text(), Map.of("site","east"), null, null, TrustLevel.OFFICIAL))) {
            assertThat(select(OWNER, List.of(HALL, bad, TEAM))).isEmpty();
        }
        for (var spaces : List.of(Set.of("ops","desk"), Set.of("course"), Set.<String>of())) {
            var scope = new RequestScope(SCOPE.dimensions(), NOW, spaces);
            assertThat(EquipmentLookup.supports(new ReasoningRequest(OWNER.question(), scope))).isFalse();
        }
        assertThat(EquipmentLookup.supports(new ReasoningRequest(OWNER.question(),
                new RequestScope(Map.of(),NOW,Set.of("ops"))))).isFalse();
    }

    @Test void neverTreatsAQuestionFragmentOrAnotherDeviceAsTheRequestedSubject() {
        for (String q : List.of("彩虹馆的投影仪由哪个维护团队负责？另外报个价", "彩虹馆的空调由哪个维护团队负责？",
                "新的彩虹馆的投影仪由哪个维护团队负责？", "秋水型的维护团队不负责什么？", "彩虹馆的投影仪维护费用是多少？")) {
            assertThat(select(new ReasoningRequest(q,SCOPE), INVENTORY)).isEmpty();
        }
    }

    @Test void retriesMultiSourceQuantityOnceAndStillRejectsFabricatedNumbers() {
        String first = """
                {"refused":false,"answer":"十人客户报价[e1]。","evidenceIds":["e1"]}
                """;
        String again = """
                {"refused":false,"answer":"小厅收费 999 元[e1]。","evidenceIds":["e1"]}
                """;
        var model = new StubChatModel(first, again);
        var docs = List.of(hit("a","小厅收费 20 元"), hit("b","大厅收费 40 元"));
        var generator = new LlmAnswerGenerator(ChatClient.create(model.model()));
        var request = new ReasoningRequest("两个厅分别怎么收费？", SCOPE);
        var criteria = new com.rerag.service.retrieval.EvidenceQuery.Request(
                request.question(), SCOPE.dimensions(), NOW, 5);
        var result = new ReasoningGraph((q,s,g) -> List.of(new SubQuestion("compare",q,criteria)),
                (sub, hits) -> new Assessment.Sufficient(hits), ignored -> docs, generator).run(request);
        assertThat(model.prompts()).hasSize(2);
        assertThat(model.prompts().getLast().getContents()).contains("数量核验").doesNotContain("十人客户");
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.VERIFICATION_FAILED);
        assertThat(result.citations()).isEmpty();
    }
}
