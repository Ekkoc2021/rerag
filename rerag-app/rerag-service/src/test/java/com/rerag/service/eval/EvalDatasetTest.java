package com.rerag.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.reasoning.RefusalReason;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EvalDatasetTest {

    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");

    @Test
    void loadsTheSyntheticTelecomDatasetFromAFile() throws Exception {
        Path path = Path.of(Objects.requireNonNull(
                getClass().getResource("/eval/synthetic-telecom-eval.json")).toURI());

        EvalDataset dataset = EvalDataset.load(path);

        assertThat(dataset.cases()).hasSize(5);
        EvalCase tariff = dataset.cases().get(0);
        assertThat(tariff.id()).isEqualTo("tariff-shop-a");
        assertThat(tariff.category()).isEqualTo(EvalCategory.TARIFF);
        assertThat(tariff.question()).isEqualTo("A 套餐在营业厅办理多少钱？");
        assertThat(tariff.productCode()).isEqualTo("A");
        assertThat(tariff.region()).isEqualTo("GE");
        assertThat(tariff.channel()).isEqualTo("shop");
        assertThat(tariff.asOf()).isEqualTo(AS_OF);
        assertThat(tariff.expectedKeywords()).containsExactly("30 GEL");
        assertThat(tariff.expectedCitationDocumentId()).isEqualTo("tariff-doc");
        assertThat(tariff.shouldRefuse()).isFalse();
        assertThat(tariff.expectedRefusalReason()).isNull();
        assertThat(tariff.grantedSpaces()).isNull();

        EvalCase refusal = dataset.cases().get(4);
        assertThat(refusal.category()).isEqualTo(EvalCategory.BUSINESS_RULE);
        assertThat(refusal.shouldRefuse()).isTrue();
        assertThat(refusal.expectedRefusalReason()).isEqualTo(RefusalReason.OUT_OF_SCOPE);
        assertThat(refusal.expectedKeywords()).isEmpty();
        assertThat(refusal.expectedCitationDocumentId()).isNull();
    }

    @Test
    void optionalFieldsDefaultWhenOmitted() {
        EvalDataset dataset = EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"shouldRefuse\":true") + "]");

        EvalCase evalCase = dataset.cases().get(0);
        assertThat(evalCase.expectedKeywords()).isEmpty();
        assertThat(evalCase.expectedCitationDocumentId()).isNull();
        assertThat(evalCase.shouldRefuse()).isTrue();
        assertThat(evalCase.expectedRefusalReason()).isNull();
        assertThat(evalCase.grantedSpaces()).isNull();
    }

    @Test
    void answerCaseDefaultsShouldRefuseToFalse() {
        EvalCase evalCase = EvalDataset.fromJson("[" + baseCase("c1") + "]").cases().get(0);

        assertThat(evalCase.shouldRefuse()).isFalse();
        assertThat(evalCase.expectedKeywords()).containsExactly("30 GEL");
    }

    @Test
    void parsesCaseLevelGrantsAndOptionalFields() {
        String json = "[" + caseWithExtra("c1",
                "\"expectedKeywords\":[\"30 GEL\",\"月费\"],"
                        + "\"expectedCitationDocumentId\":\"tariff-doc\","
                        + "\"grantedSpaces\":[\"retail\",\"private\"]") + "]";

        EvalCase evalCase = EvalDataset.fromJson(json).cases().get(0);

        assertThat(evalCase.expectedKeywords()).containsExactly("30 GEL", "月费");
        assertThat(evalCase.expectedCitationDocumentId()).isEqualTo("tariff-doc");
        assertThat(evalCase.grantedSpaces()).containsExactly("retail", "private");
    }

    @Test
    void trimsExpectedKeywordsAndGrantedSpaces() {
        String json = "[" + caseWithExtra("c1",
                "\"expectedKeywords\":[\"  30 GEL  \",\" 月费 \"],"
                        + "\"grantedSpaces\":[\" retail \",\"  case-space  \"]") + "]";

        EvalCase evalCase = EvalDataset.fromJson(json).cases().get(0);

        assertThat(evalCase.expectedKeywords()).containsExactly("30 GEL", "月费");
        assertThat(evalCase.grantedSpaces()).containsExactly("retail", "case-space");
    }

    @Test
    void parsesTravelCaseWithGenericDimensionsAndOptionalLegacyFields() {
        String json = """
                [{"id":"travel-meal","category":"TARIFF","question":"Tbilisi 出差餐费多少？",
                  "dimensions":{"city":"Tbilisi","employeeLevel":"gold"},
                  "asOf":"2026-06-01T00:00:00Z","expectedKeywords":["50 GEL"],
                  "grantedSpaces":["travel"]}]
                """;

        EvalCase evalCase = EvalDataset.fromJson(json).cases().get(0);

        assertThat(evalCase.dimensions())
                .containsEntry("city", "Tbilisi").containsEntry("employeeLevel", "gold");
        assertThat(evalCase.productCode()).isNull();
        assertThat(evalCase.region()).isNull();
        assertThat(evalCase.channel()).isNull();
        assertThat(evalCase.grantedSpaces()).containsExactly("travel");
    }

    @Test
    void rejectsInvalidGenericDimensionsAndMissingLegacyFieldsWithoutDimensions() {
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + baseCase("c1").replace("\"productCode\":\"A\",\"region\":\"GE\","
                        + "\"channel\":\"shop\",", "") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("productCode");
        String travelWithoutLegacy = """
                [{"id":"t","category":"TARIFF","question":"q","asOf":"2026-06-01T00:00:00Z",
                  "dimensions":{"City":"Tbilisi"},"shouldRefuse":true}]
                """;
        assertThatThrownBy(() -> EvalDataset.fromJson(travelWithoutLegacy))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("dimensions");
        String conflicting = """
                [{"id":"t","category":"TARIFF","question":"q","asOf":"2026-06-01T00:00:00Z",
                  "productCode":"B","dimensions":{"product":"A"},"shouldRefuse":true}]
                """;
        assertThatThrownBy(() -> EvalDataset.fromJson(conflicting))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("conflicts");
    }

    @Test
    void rejectsDuplicateIds() {
        String json = "[" + baseCase("dup") + "," + baseCase("dup") + "]";

        assertThatThrownBy(() -> EvalDataset.fromJson(json))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("Duplicate")
                .hasMessageContaining("dup");
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "category", "question", "productCode", "region", "channel", "asOf"})
    void rejectsMissingRequiredFields(String field) {
        String json = "[" + caseWithout(field) + "]";

        assertThatThrownBy(() -> EvalDataset.fromJson(json))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining(field);
    }

    @Test
    void rejectsAnswerCaseWithoutExpectedKeywords() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + caseWithExtra("c1", null) + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords")
                .hasMessageContaining("shouldRefuse");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"expectedKeywords\":[]") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords")
                .hasMessageContaining("shouldRefuse");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"shouldRefuse\":false") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords")
                .hasMessageContaining("shouldRefuse");
    }

    @Test
    void rejectsBlankAndNonTextRequiredFields() {
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + baseCase("c1").replace("\"category\":\"TARIFF\"", "\"category\":42") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("category");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + baseCase("").replace("\"id\":\"\"", "\"id\":\" \"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("id");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + baseCase("c1").replace("\"question\":\"A 套餐多少钱？\"", "\"question\":123") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("question");
    }

    @Test
    void rejectsUnknownCategory() {
        String json = "[" + baseCase("c1").replace("TARIFF", "UNKNOWN") + "]";

        assertThatThrownBy(() -> EvalDataset.fromJson(json))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("category")
                .hasMessageContaining("UNKNOWN");
    }

    @Test
    void rejectsInvalidAsOfTimestamp() {
        String json = "[" + baseCase("c1").replace("2026-06-01T00:00:00Z", "2026-06-01") + "]";

        assertThatThrownBy(() -> EvalDataset.fromJson(json))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("asOf");
    }

    @Test
    void rejectsMalformedJsonAndNonArrayRoot() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[{"))
                .isInstanceOf(EvalDatasetException.class);
        assertThatThrownBy(() -> EvalDataset.fromJson("{\"cases\":[]}"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("array");
        assertThatThrownBy(() -> EvalDataset.fromJson("[]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void rejectsInvalidExpectedKeywords() {
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"expectedKeywords\":\"30 GEL\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"expectedKeywords\":[\"30 GEL\",78]") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords");
        assertThatThrownBy(() -> EvalDataset.fromJson(
                "[" + caseWithExtra("c1", "\"expectedKeywords\":[\" \"]") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedKeywords");
    }

    @Test
    void rejectsInvalidExpectedCitationDocumentIdAndShouldRefuseTypes() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"expectedCitationDocumentId\":\" \"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedCitationDocumentId");
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"shouldRefuse\":\"yes\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("shouldRefuse");
    }

    @Test
    void rejectsExpectedRefusalReasonWithoutShouldRefuseOrUnknownReason() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"expectedRefusalReason\":\"NO_EVIDENCE\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedRefusalReason")
                .hasMessageContaining("shouldRefuse");
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + caseWithExtra("c1",
                "\"shouldRefuse\":true,\"expectedRefusalReason\":\"NOPE\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("expectedRefusalReason")
                .hasMessageContaining("NOPE");
    }

    @Test
    void rejectsInvalidGrantedSpaces() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"grantedSpaces\":\"retail\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("grantedSpaces");
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"grantedSpaces\":[\"retail\",\"   \"]") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("grantedSpaces");
    }

    @Test
    void rejectsUnknownJsonFields() {
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"expctedKeywords\":[\"30 GEL\"]") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("unknown")
                .hasMessageContaining("expctedKeywords");
        assertThatThrownBy(() -> EvalDataset.fromJson("[" + answerCaseWithExtra("c1",
                "\"expectedCitationDoc\":\"tariff-doc\"") + "]"))
                .isInstanceOf(EvalDatasetException.class)
                .hasMessageContaining("unknown")
                .hasMessageContaining("expectedCitationDoc");
    }

    @Test
    void rejectsNullInput() {
        assertThatThrownBy(() -> EvalDataset.fromJson((String) null))
                .isInstanceOf(EvalDatasetException.class);
    }

    private static String baseCase(String id) {
        return asObject(answerFields(id));
    }

    private static String caseWithout(String omitted) {
        Map<String, String> fields = requiredFields("c1");
        fields.remove(omitted);
        return asObject(fields);
    }

    private static String caseWithExtra(String id, String extraJson) {
        return appendExtra(requiredFields(id), extraJson);
    }

    private static String answerCaseWithExtra(String id, String extraJson) {
        return appendExtra(answerFields(id), extraJson);
    }

    private static String appendExtra(Map<String, String> fields, String extraJson) {
        String base = asObject(fields);
        if (extraJson == null) {
            return base;
        }
        return base.substring(0, base.length() - 1) + "," + extraJson + "}";
    }

    private static String asObject(Map<String, String> fields) {
        return "{" + fields.entrySet().stream()
                .map(entry -> "\"" + entry.getKey() + "\":" + entry.getValue())
                .collect(Collectors.joining(",")) + "}";
    }

    private static Map<String, String> requiredFields(String id) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", "\"" + id + "\"");
        fields.put("category", "\"TARIFF\"");
        fields.put("question", "\"A 套餐多少钱？\"");
        fields.put("productCode", "\"A\"");
        fields.put("region", "\"GE\"");
        fields.put("channel", "\"shop\"");
        fields.put("asOf", "\"2026-06-01T00:00:00Z\"");
        return fields;
    }

    private static Map<String, String> answerFields(String id) {
        Map<String, String> fields = requiredFields(id);
        fields.put("expectedKeywords", "[\"30 GEL\"]");
        return fields;
    }
}
