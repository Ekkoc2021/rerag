package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.reasoning.testsupport.ReasoningFixtures;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Deterministic citation and number verification. The answer text is authoritative and verified
 * sentence by sentence: every sentence that contains a number must carry its own {@code [eN]}
 * markers, and each number (including sign and unit) must occur in the evidence cited by that
 * sentence. Unsupported units, currency symbols and non-ASCII numerals fail closed.
 */
class AnswerVerifierTest {
    @Test
    void aCourseIdentifierNeedsItsOwnEvidenceAndCannotBeUsedAsAPrice() {
        var evidence = List.of(ReasoningFixtures.hit("guide", "宽带 701 号套餐每月收费 89 元。"));
        String claim = "701 号套餐月费 89 元[e1]。";
        assertThat(AnswerVerifier.verify(claim, evidence, evidence, true).verified()).isTrue();
        assertThat(AnswerVerifier.verify(claim, evidence, evidence, false).verified()).isFalse();
        for (String wrong : List.of("702 号套餐月费 89 元", "月费 701 元", "89 号套餐", "701 号套餐月费 99 元")) {
            assertThat(AnswerVerifier.verify(wrong+"[e1]。", evidence, evidence, true).verified())
                    .as(wrong).isFalse();
        }
    }

    @Test
    void aHeadCountCannotBeBorrowedFromMoneyOrAttendanceTotals() {
        var evidence = List.of(ReasoningFixtures.hit("room", "松影厅可容纳 8 人，费用 60 元。"));
        assertThat(AnswerVerifier.verify("容量为 8 人[e1]。", evidence, evidence).verified()).isTrue();
        for (String quantity : List.of("8 人次", "8 人民币", "8 人天", "60 人", "8 元", "9 人")) {
            assertThat(AnswerVerifier.verify(quantity + "[e1]。", evidence, evidence).verified())
                    .as(quantity).isFalse();
        }
    }
    @Test void aTupleIsATechnicalLiteralOnlyInCourseEvidenceAndMustBeCited() {
        var hit = ReasoningFixtures.hit("source","三元组数据包含问题、相关文档和不相关文档。");
        var sources = List.of(hit);
        String statement = "三元组包含问题、相关文档和不相关文档[e1]。";
        assertThat(AnswerVerifier.verify(statement,sources,sources,true).verified()).isTrue();
        assertThat(AnswerVerifier.verify(statement,sources,sources,false).verified()).isFalse();
        for (String wrong : List.of("三元","十三元组","二元组","三元组价格三元","三十元")) {
            assertThat(AnswerVerifier.verify(wrong+"[e1]。",sources,sources,true).verified()).as(wrong).isFalse();
        }
    }

    private static final Instant AS_OF = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant TOMORROW = AS_OF.plusSeconds(86_400);
    private static final EvidenceHit SHOP_TARIFF = ReasoningFixtures.hit("shop-tariff",
            "营业厅 A 套餐每月 30 GEL，含 100GB 流量，合约期 24 个月，2026-06-01 生效。");
    private static final EvidenceHit EXPERIENCE_NOTE = ReasoningFixtures.hit("experience-note",
            "经验工单：有客户反馈营业厅价格为 40 GEL。");

    @Test
    void anAnswerWhoseNumbersAllAppearInTheCitedEvidencePasses() {
        String answer = "A 套餐每月 30 GEL，含 100GB 流量，合约期 24 个月，"
                + "生效日期 2026-06-01 [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
        assertThat(verification.violation()).isEmpty();
        assertThat(verification.citations()).containsExactly(SHOP_TARIFF);
    }

    @Test
    void aNumberAbsentFromTheCitedEvidenceFailsVerification() {
        String answer = "A 套餐每月 99 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("99"));
        assertThat(verification.citations()).isEmpty();
    }

    @Test
    void aNumberPresentOnlyInUncitedEvidenceFailsVerification() {
        // e1 is the experience note (40 GEL); e2 is the shop tariff (30 GEL).
        String answer = "营业厅价格为 40 GEL [e2]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(SHOP_TARIFF), List.of(SHOP_TARIFF, EXPERIENCE_NOTE));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("40"));
    }

    @Test
    void aSentenceCannotBorrowANumberFromEvidenceCitedByAnotherSentence() {
        // The global cited set contains e1 (40 GEL), but the sentence citing e2 must find 40 in e2.
        String answer = "营业厅价格 30 GEL [e2]。附加费用 40 GEL [e2]。详见 [e1]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(SHOP_TARIFF, EXPERIENCE_NOTE), List.of(SHOP_TARIFF, EXPERIENCE_NOTE));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("40"));
    }

    @Test
    void eachSentenceMayCiteItsOwnEvidenceWithItsOwnNumbers() {
        String answer = "营业厅价格 30 GEL [e2]。经验价格 40 GEL [e1]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(SHOP_TARIFF, EXPERIENCE_NOTE), List.of(SHOP_TARIFF, EXPERIENCE_NOTE));

        assertThat(verification.verified()).isTrue();
        assertThat(verification.citations()).containsExactly(SHOP_TARIFF, EXPERIENCE_NOTE);
    }

    @Test
    void aSentenceWithANumberButNoCitationFailsEvenWhenAnotherSentenceIsCited() {
        String answer = "A 套餐 30 GEL。说明见 [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @Test
    void anAnswerWithoutACitationMarkerFailsVerification() {
        String answer = "A 套餐每月 30 GEL。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @Test
    void aBareEvidenceNumberIsNotACitation() {
        String answer = "A 套餐每月 30 GEL，见 e1。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @Test
    void fullWidthBracketsAndFullWidthLettersAreRecognizedAsACitation() {
        String answer = "A 套餐每月 30 GEL ［ｅ１］。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
        assertThat(verification.citations()).containsExactly(SHOP_TARIFF);
    }

    @Test
    void anUppercaseCitationReferenceIsAccepted() {
        String answer = "A 套餐每月 30 GEL [E1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void aFabricatedCitationMarkerFailsVerification() {
        String answer = "A 套餐每月 30 GEL [e9]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("e9"));
    }

    @Test
    void aDeclaredCitationOutsideTheEligibleEvidenceFailsVerification() {
        String answer = "A 套餐每月 30 GEL [e1]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(EXPERIENCE_NOTE), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("experience-note"));
    }

    @Test
    void aUnitMustMatchTheCitedEvidenceUnit() {
        EvidenceHit dataPlan = ReasoningFixtures.hit("data-plan", "含 30GB 流量");
        String answer = "A 套餐价格为 30 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(dataPlan), List.of(dataPlan));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("30"));
    }

    @Test
    void aNumberPrecededByLettersIsRecognizedAndAGelPrefixBindsTheUnit() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification gelPrefix = AnswerVerifier.verify(
                "价格为 GEL30 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(gelPrefix.verified()).isTrue();

        AnswerVerifier.Verification usdPrefix = AnswerVerifier.verify(
                "价格为 USD30 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(usdPrefix.verified()).isFalse();
        assertThat(usdPrefix.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("USD"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"$30", "30€", "30¥", "30%", "30₽"})
    void currencySymbolsAndPercentFailClosed(String amount) {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格为 " + amount + " [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"$", "€", "£", "¥", "%"})
    void whitespaceSeparatedCurrencySymbolPrefixesFail(String symbol) {
        EvidenceHit bare = ReasoningFixtures.hit("bare", "价格 30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                symbol + " 30 [e1]。", List.of(bare), List.of(bare));

        assertThat(verification.verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"USD", "CNY", "RMB", "EUR", "GBP", "JPY"})
    void whitespaceSeparatedCurrencyCodePrefixesFail(String code) {
        EvidenceHit bare = ReasoningFixtures.hit("bare", "价格 30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                code + " 30 [e1]。", List.of(bare), List.of(bare));

        assertThat(verification.verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"30(GB)", "30-GB", "30‰", "30°", "30′"})
    void unsupportedUnitSymbolsAfterANumberFailClosed(String amount) {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GB");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格为 " + amount + " [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aBareAnswerNumberDoesNotMatchEvidenceWithAUnit() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification bare = AnswerVerifier.verify(
                "价格为 30 [e1]。", List.of(tariff), List.of(tariff));
        assertThat(bare.verified()).isFalse();

        AnswerVerifier.Verification withUnit = AnswerVerifier.verify(
                "价格为 30 GEL [e1]。", List.of(tariff), List.of(tariff));
        assertThat(withUnit.verified()).isTrue();
    }

    @Test
    void currencyWordUnitsAreExactAndDoNotFallBackToShorterUnits() {
        EvidenceHit day = ReasoningFixtures.hit("day", "价格 30 日");
        EvidenceHit dollar = ReasoningFixtures.hit("dollar", "价格 30 美元");
        EvidenceHit yuan = ReasoningFixtures.hit("yuan", "价格 30 元");

        assertThat(AnswerVerifier.verify("价格为 30 日元 [e1]。",
                List.of(day), List.of(day)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("价格为 30 美元 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("价格为 30 美元 [e1]。",
                List.of(yuan), List.of(yuan)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("价格为 30 元 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("价格为 30 元 [e1]。",
                List.of(yuan), List.of(yuan)).verified()).isTrue();
    }

    @Test
    void currencyWordSuffixesUseTheLongestExactPrefix() {
        EvidenceHit dollar = ReasoningFixtures.hit("dollar", "价格 30 美元");
        EvidenceHit yuan = ReasoningFixtures.hit("yuan", "价格 30 元");
        EvidenceHit yen = ReasoningFixtures.hit("yen", "价格 30 日元");

        assertThat(AnswerVerifier.verify("价格为 30 美元起 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("价格为 30美元每月 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("价格为 30 日元 [e1]。",
                List.of(yen), List.of(yen)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("价格为 30 元起 [e1]。",
                List.of(yuan), List.of(yuan)).verified()).isTrue();
        // If 日元 fell back to 日, this would wrongly borrow the 30 日 evidence.
        EvidenceHit day = ReasoningFixtures.hit("day", "价格 30 日");
        assertThat(AnswerVerifier.verify("价格为 30 日元 [e1]。",
                List.of(day), List.of(day)).verified()).isFalse();
    }

    @Test
    void evidenceCurrencyWordUnitsAreBorrowableOnlyWithTheSameUnit() {
        EvidenceHit dollar = ReasoningFixtures.hit("dollar", "价格 30 美元");
        EvidenceHit symbol = ReasoningFixtures.hit("symbol", "价格 30$");

        assertThat(AnswerVerifier.verify("价格为 30 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("价格为 30 美元 [e1]。",
                List.of(dollar), List.of(dollar)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("价格为 30 [e1]。",
                List.of(symbol), List.of(symbol)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("价格为 30$ [e1]。",
                List.of(symbol), List.of(symbol)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "€", "£", "¥"})
    void evidenceNumbersWithPercentOrCurrencySymbolsAreNotBorrowable(String symbol) {
        EvidenceHit hit = ReasoningFixtures.hit("symbol", "价格 30" + symbol);

        assertThat(AnswerVerifier.verify("价格为 30 [e1]。",
                List.of(hit), List.of(hit)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"A1", "E2E", "WiFi6", "B2B"})
    void identifiersPresentInTheCitedEvidencePass(String identifier) {
        EvidenceHit hit = ReasoningFixtures.hit("identifier", "设备 " + identifier + " 支持该能力");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "设备 " + identifier + " [e1]。", List.of(hit), List.of(hit));

        assertThat(verification.verified()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"A1", "E2E", "WiFi6", "B2B"})
    void identifiersMissingFromTheCitedEvidenceFail(String identifier) {
        EvidenceHit hit = ReasoningFixtures.hit("identifier", "设备 X9 支持该能力");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "设备 " + identifier + " [e1]。", List.of(hit), List.of(hit));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains(identifier));
    }

    @Test
    void anIdentifierMustComeFromTheEvidenceCitedByItsOwnSentence() {
        EvidenceHit first = ReasoningFixtures.hit("ev-1", "设备 B2");
        EvidenceHit second = ReasoningFixtures.hit("ev-2", "设备 A1");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "设备 A1 [e1]。设备 B2 [e2]。", List.of(first, second), List.of(first, second));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("A1"));
    }

    @Test
    void aCurrencyPrefixedAmountIsNeverRescuedAsAnIdentifier() {
        EvidenceHit hit = ReasoningFixtures.hit("usd", "型号 USD30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "型号 USD30 [e1]。", List.of(hit), List.of(hit));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void multiSegmentIdentifiersAreCheckedSegmentBySegment() {
        EvidenceHit both = ReasoningFixtures.hit("both", "型号 A1-B2");
        assertThat(AnswerVerifier.verify("型号 A1-B2 [e1]。",
                List.of(both), List.of(both)).verified()).isTrue();

        EvidenceHit onlyFirst = ReasoningFixtures.hit("only-first", "型号 A1");
        assertThat(AnswerVerifier.verify("型号 A1-B2 [e1]。",
                List.of(onlyFirst), List.of(onlyFirst)).verified()).isFalse();
    }

    @Test
    void identifierLengthIsCapped() {
        String atLimit = "A" + "1".repeat(63);
        EvidenceHit limited = ReasoningFixtures.hit("limited", "型号 " + atLimit);
        assertThat(AnswerVerifier.verify("型号 " + atLimit + " [e1]。",
                List.of(limited), List.of(limited)).verified()).isTrue();

        String tooLong = "A" + "1".repeat(64);
        EvidenceHit longHit = ReasoningFixtures.hit("long", "型号 " + tooLong);
        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "型号 " + tooLong + " [e1]。", List.of(longHit), List.of(longHit));
        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("too long"));
    }

    @Test
    void groupedNumberWithANonUnitSuffixIsOneIdentifierToken() {
        EvidenceHit partial = ReasoningFixtures.hit("partial", "端口 200Gbps，版本 1");
        assertThat(AnswerVerifier.verify("1,200Gbps [e1]。",
                List.of(partial), List.of(partial)).verified()).isFalse();

        EvidenceHit exact = ReasoningFixtures.hit("exact", "端口 1,200Gbps");
        assertThat(AnswerVerifier.verify("1,200Gbps [e1]。",
                List.of(exact), List.of(exact)).verified()).isTrue();
    }

    @Test
    void groupedNumberWithAWhitelistUnitStaysNumeric() {
        EvidenceHit hit = ReasoningFixtures.hit("capacity", "容量 1,200GB");

        assertThat(AnswerVerifier.verify("1,200GB [e1]。",
                List.of(hit), List.of(hit)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("200GB [e1]。",
                List.of(hit), List.of(hit)).verified()).isFalse();
    }

    @Test
    void malformedGroupingFailsBeforeIdentifierHandling() {
        EvidenceHit malformed = ReasoningFixtures.hit("malformed-id", "型号 1,2000A");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "型号 1,2000A [e1]。", List.of(malformed), List.of(malformed));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("malformed"));
    }

    @Test
    void evidenceIdentifiersAreMaskedBeforeNumbersCanBeBorrowed() {
        EvidenceHit hit = ReasoningFixtures.hit("g2g", "支持 G2G 漫游");

        assertThat(AnswerVerifier.verify("2 G [e1]。",
                List.of(hit), List.of(hit)).verified()).isFalse();
    }

    @Test
    void identifierMatchingUsesNfkcEvidenceText() {
        EvidenceHit hit = ReasoningFixtures.hit("fullwidth", "设备 Ａ１");

        assertThat(AnswerVerifier.verify("设备 A1 [e1]。",
                List.of(hit), List.of(hit)).verified()).isTrue();
    }

    @Test
    void identifierBoundariesTreatAnyUnicodeLetterAsATokenCharacter() {
        EvidenceHit before = ReasoningFixtures.hit("cyrillic-before", "设备 ХA1");
        assertThat(AnswerVerifier.verify("设备 A1 [e1]。",
                List.of(before), List.of(before)).verified()).isFalse();

        EvidenceHit after = ReasoningFixtures.hit("cyrillic-after", "设备 A1Х");
        assertThat(AnswerVerifier.verify("设备 A1 [e1]。",
                List.of(after), List.of(after)).verified()).isFalse();
    }

    @Test
    void aCitationMarkerBetweenAWordAndADigitFails() {
        EvidenceHit hit = ReasoningFixtures.hit("wifi", "设备 WiFi6");

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify("设备 WiFi[e1]6。", List.of(hit), List.of(hit));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("embedded"));
    }

    @Test
    void identifiersAreCaseSensitive() {
        EvidenceHit hit = ReasoningFixtures.hit("case", "设备 WiFi6");

        assertThat(AnswerVerifier.verify("设备 wifi6 [e1]。",
                List.of(hit), List.of(hit)).verified()).isFalse();
    }

    @Test
    void identifiersMustBeBoundedTokensInTheEvidence() {
        EvidenceHit longer = ReasoningFixtures.hit("longer", "设备 A10");
        assertThat(AnswerVerifier.verify("设备 A1 [e1]。",
                List.of(longer), List.of(longer)).verified()).isFalse();

        EvidenceHit prefixed = ReasoningFixtures.hit("prefixed", "设备 XA1");
        assertThat(AnswerVerifier.verify("设备 A1 [e1]。",
                List.of(prefixed), List.of(prefixed)).verified()).isFalse();
    }

    @Test
    void identifierAndNumberInTheSameSentenceAreBothVerified() {
        EvidenceHit hit = ReasoningFixtures.hit("both", "设备 A1，价格 30 GEL");

        assertThat(AnswerVerifier.verify("设备 A1 30 GEL [e1]。",
                List.of(hit), List.of(hit)).verified()).isTrue();
    }

    @Test
    void anIdentifierWithoutACitationFails() {
        EvidenceHit hit = ReasoningFixtures.hit("identifier", "设备 A1");

        assertThat(AnswerVerifier.verify("设备 A1。",
                List.of(hit), List.of(hit)).verified()).isFalse();
    }

    @Test
    void datesAndTimesAreComparedAsWholeTokens() {
        EvidenceHit tariff = ReasoningFixtures.hit("dated",
                "生效日期 2026-06-01，时间 10:30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "2026-06-01 10:30 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void aPermutedDateFailsEvenWhenAllComponentsExistInTheEvidence() {
        EvidenceHit tariff = ReasoningFixtures.hit("dated", "生效日期 2026-06-01");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "生效日期 2026-01-06 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("date"));
    }

    @Test
    void aDifferentTimeFails() {
        EvidenceHit tariff = ReasoningFixtures.hit("timed", "开始时间 10:30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "开始时间 10:31 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void slashAndDashDateSeparatorsDescribeTheSameDate() {
        EvidenceHit tariff = ReasoningFixtures.hit("dated", "生效日期 2026-06-01");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "生效日期 2026/06/01 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void aBareNumberCannotBorrowFromADateComponent() {
        EvidenceHit tariff = ReasoningFixtures.hit("dated", "生效日期 2026-06-01");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "月份为 06 [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aDateWithoutACitationFails() {
        EvidenceHit tariff = ReasoningFixtures.hit("dated", "生效日期 2026-06-01");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "生效日期 2026-06-01。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @Test
    void signsBeforeAPrefixUnitAreBoundToTheNumber() {
        EvidenceHit refund = ReasoningFixtures.hit("refund", "退款 -30 GEL");

        assertThat(AnswerVerifier.verify("退款为 -GEL30 [e1]。",
                List.of(refund), List.of(refund)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("退款为 −GEL30 [e1]。",
                List.of(refund), List.of(refund)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("退款为 负GEL30 [e1]。",
                List.of(refund), List.of(refund)).verified()).isTrue();
    }

    @Test
    void aSignBeforeAPrefixUnitMustStillMatchTheEvidence() {
        EvidenceHit positive = ReasoningFixtures.hit("positive", "退款 30 GEL");

        assertThat(AnswerVerifier.verify("退款为 -GEL30 [e1]。",
                List.of(positive), List.of(positive)).verified()).isFalse();
    }

    @Test
    void conflictingSignsBeforeAPrefixUnitFailClosed() {
        EvidenceHit refund = ReasoningFixtures.hit("refund", "退款 -30 GEL");

        assertThat(AnswerVerifier.verify("退款为 -GEL-30 [e1]。",
                List.of(refund), List.of(refund)).verified()).isFalse();
    }

    @Test
    void aCitationMarkerEmbeddedInsideANumberFails() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格为 3[e1]0 GEL [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("embedded"));
    }

    @Test
    void nonAsciiLettersAfterANumberFailClosed() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格为 30 руб [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"−30", "负30", "- 30", "负 30"})
    void minusSignVariantsAreNormalizedAndMatched(String amount) {
        EvidenceHit refund = ReasoningFixtures.hit("refund", "退款 -30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "退款为 " + amount + " GEL [e1]。", List.of(refund), List.of(refund));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void aMinusSignMustStillMatchTheEvidenceSign() {
        EvidenceHit positive = ReasoningFixtures.hit("positive", "退款 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "退款为 −30 GEL [e1]。", List.of(positive), List.of(positive));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aNegativeNumberDoesNotMatchItsPositiveForm() {
        String answer = "A 套餐价格为 -30 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aPositiveAnswerNumberDoesNotMatchANegativeEvidenceNumber() {
        EvidenceHit refund = ReasoningFixtures.hit("refund", "退款 -30 GEL");
        String answer = "退款金额为 30 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(refund), List.of(refund));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void nonAsciiDecimalDigitsAlwaysRefuse() {
        // Arabic-Indic digits are not normalized to ASCII by NFKC.
        String answer = "价格为 ٣٠ GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("digit"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"三天", "三百元", "两小时", "三百美元"})
    void chineseNumeralQuantitiesFollowedByUnitsFail(String quantity) {
        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                quantity + " 30 GEL [e1]。", List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("Chinese"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"一次性", "一下", "两者", "十分", "万一", "一样", "一切", "一致"})
    void commonChineseWordsThatAreNotQuantitiesAreAllowed(String word) {
        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                word + "费用 30 GEL [e1]。", List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void arabicDigitsRemainAccepted() {
        AnswerVerifier.Verification arabic = AnswerVerifier.verify(
                "价格为 30 GEL [e1]。", List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(arabic.verified()).isTrue();
    }

    @Test
    void groupedNumbersAreNormalizedAsAWholeAndCannotBeBorrowedAsParts() {
        EvidenceHit grouped = ReasoningFixtures.hit("grouped", "费用 1,200 GEL");
        EvidenceHit plain = ReasoningFixtures.hit("plain", "费用 1200 GEL");

        assertThat(AnswerVerifier.verify("费用 1,200 GEL [e1]。",
                List.of(grouped), List.of(grouped)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("费用 1，200 GEL [e1]。",
                List.of(grouped), List.of(grouped)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("费用 1,200 GEL [e1]。",
                List.of(plain), List.of(plain)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("费用 200 GEL [e1]。",
                List.of(grouped), List.of(grouped)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("费用 1 GEL [e1]。",
                List.of(grouped), List.of(grouped)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1,2000", "12,3456", "1234,567", "1,20",
            "1, 200", "1,[e1]200", "1， 200"
    })
    void malformedGroupedNumbersFailInsteadOfBeingTruncated(String amount) {
        EvidenceHit plain = ReasoningFixtures.hit("plain", "费用 1200 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "费用 " + amount + " GEL [e1]。", List.of(plain), List.of(plain));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("malformed"));
    }

    @Test
    void spacedThousandsGroupingIsOneNumberAndCannotBeBorrowedAsParts() {
        EvidenceHit space = ReasoningFixtures.hit("space", "月费 1 200 GEL");
        assertThat(AnswerVerifier.verify("1 200 GEL [e1]。",
                List.of(space), List.of(space)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("200 GEL [e1]。",
                List.of(space), List.of(space)).verified()).isFalse();

        EvidenceHit nbsp = ReasoningFixtures.hit("nbsp", "月费 1 200 GEL");
        assertThat(AnswerVerifier.verify("1 200 GEL [e1]。",
                List.of(nbsp), List.of(nbsp)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("200 GEL [e1]。",
                List.of(nbsp), List.of(nbsp)).verified()).isFalse();

        EvidenceHit narrow = ReasoningFixtures.hit("narrow", "月费 1 200 GEL");
        assertThat(AnswerVerifier.verify("1 200 GEL [e1]。",
                List.of(narrow), List.of(narrow)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("200 GEL [e1]。",
                List.of(narrow), List.of(narrow)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"AMD30", "AUD30", "CHF30", "AMD 30", "AUD: 30", "USD: 30", "30AMD"})
    void unknownCurrencyCodeStylePrefixesFail(String amount) {
        EvidenceHit bare = ReasoningFixtures.hit("bare", "价格 30");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格 " + amount + " [e1]。", List.of(bare), List.of(bare));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aCitationAdjacentBetweenANumberAndAUnitFails() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "价格 30[e1]GEL [e1]。", List.of(tariff), List.of(tariff));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("embedded"));
    }

    @Test
    void citationsAdjacentToOneSideOnlyStillPass() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "5G 30 GEL");

        assertThat(AnswerVerifier.verify("5G[e1] 30 GEL[e1]。",
                List.of(tariff), List.of(tariff)).verified()).isTrue();
    }

    @Test
    void chineseNumeralQuantityCheckIgnoresCitationsInsideTheQuantity() {
        EvidenceHit hit = ReasoningFixtures.hit("three-days", "有效期 三天");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "三[e1]天。", List.of(hit), List.of(hit));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("Chinese"));
    }

    @Test
    void malformedEvidenceGroupingDoesNotLeakTheTrailingFragment() {
        EvidenceHit malformed = ReasoningFixtures.hit("malformed", "费用 1,2000 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "费用 0 GEL [e1]。", List.of(malformed), List.of(malformed));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void malformedWhitespaceGroupingInEvidenceIsNotBorrowable() {
        EvidenceHit malformed = ReasoningFixtures.hit("malformed-space", "月费 1, 200 GEL");

        assertThat(AnswerVerifier.verify("200 GEL [e1]。",
                List.of(malformed), List.of(malformed)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"5G", "100Mbps", "20Kbps", "500ms", "2GHz", "800MHz", "2TB", "1PB"})
    void extendedAsciiUnitsAreRecognizedWhenPresentInTheEvidence(String amount) {
        EvidenceHit hit = ReasoningFixtures.hit("unit", "规格 " + amount);

        assertThat(AnswerVerifier.verify("规格 " + amount + " [e1]。",
                List.of(hit), List.of(hit)).verified()).isTrue();
    }

    @Test
    void anOrdinaryChinesePrefixEndingInYuanIsNotTreatedAsCurrency() {
        EvidenceHit era = ReasoningFixtures.hit("era", "公元 2026 年，资费 30 GEL");

        AnswerVerifier.Verification verification = AnswerVerifier.verify(
                "公元2026年 30 GEL [e1]。", List.of(era), List.of(era));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void exactCurrencyWordPrefixesStillFail() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "价格 30 GEL");

        assertThat(AnswerVerifier.verify("美元30 [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isFalse();
        assertThat(AnswerVerifier.verify("$30 [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isFalse();
    }

    @Test
    void prefixAsciiUnitsMustTouchTheNumberAndEarlierWordsAreNotPrefixes() {
        EvidenceHit tariff = ReasoningFixtures.hit("tariff", "套餐 30 GEL，5G 100Mbps");

        assertThat(AnswerVerifier.verify("套餐 A 30 GEL [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("5G 30 GEL [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("5G 100Mbps [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("套餐 A GEL30 [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isTrue();
        assertThat(AnswerVerifier.verify("套餐 A USD30 [e1]。",
                List.of(tariff), List.of(tariff)).verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[e1]。", "[e1]:", "[e1]()", "[e1]+​"})
    void anAnswerWithOnlyCitationsAndSymbolsFailsVerification(String answer) {
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1. 价格 30 GEL [e1]。",
            "1、 价格 30 GEL [e1]。",
            "1) 价格 30 GEL [e1]。",
            "1.价格 30 GEL [e1]。",
            "1、价格 30 GEL [e1]。",
            "999. 价格 30 GEL [e1]。",
            "30. 套设备 [e1]。",
            "30、40 GEL [e1]。",
            "30.GEL [e1]。",
            "30. GEL [e1]。"
    })
    void numberedListsAndSentenceInitialAmountsAreTreatedAsLiteralText(String answer) {
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void aFourDigitYearFollowedByAPeriodIsNotTreatedAsAListMarker() {
        // A list marker is short; a year must stay visible as a number and therefore needs a
        // citation in its own sentence.
        String answer = "2026. 价格 30 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "价格 30 GEL。[e1]。",
            "[e1]。价格 30 GEL。"
    })
    void citationOnlyFragmentsMergeIntoTheAdjacentSentence(String answer) {
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"。", "；", ";", "！", "?", ". "})
    void sentenceDelimitersSplitSentences(String delimiter) {
        String answer = "价格 30 GEL" + delimiter + "附加 40 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("citation"));
    }

    @Test
    void aNewlineAlsoSplitsSentences() {
        String answer = "价格 30 GEL\n附加 40 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void unitCaseAndChineseGePrefixesAreNormalized() {
        assertThat(verified("价格 30 GEL [e1]。",
                ReasoningFixtures.hit("lower", "价格 30 gel"))).isTrue();
        assertThat(verified("期限 24 个月 [e1]。",
                ReasoningFixtures.hit("month", "期限 24 月"))).isTrue();
        assertThat(verified("时长 5 个小时 [e1]。",
                ReasoningFixtures.hit("hour", "时长 5 小时"))).isTrue();
        assertThat(verified("工期 3 个工作日 [e1]。",
                ReasoningFixtures.hit("workday", "工期 3 工作日"))).isTrue();
    }

    @Test
    void aBlankAnswerFailsVerification() {
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(" ", List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("blank"));
    }

    @Test
    void anAnswerDeclaringNoCitationsFailsVerification() {
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify("价格 30 GEL [e1]", List.of(), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("declared no citations"));
    }

    @Test
    void numbersOutsideTheGeneratorVisibleEvidenceDoNotValidate() {
        String longText = "填".repeat(PromptText.MAX_EVIDENCE_TEXT_LENGTH) + " 999 GEL";
        EvidenceHit truncated = ReasoningFixtures.hit("truncated", longText);
        String answer = "价格为 999 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(truncated), List.of(truncated));

        assertThat(verification.verified()).isFalse();
        assertThat(verification.violation()).hasValueSatisfying(reason ->
                assertThat(reason).contains("999"));
    }

    @Test
    void aNumberInsideTheGeneratorVisiblePrefixStillValidates() {
        String longText = "888 GEL " + "填".repeat(PromptText.MAX_EVIDENCE_TEXT_LENGTH) + " 999 GEL";
        EvidenceHit truncated = ReasoningFixtures.hit("truncated", longText);
        String answer = "价格为 888 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(truncated), List.of(truncated));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void numbersInNonTextEvidenceFieldsDoNotValidate() {
        EvidenceHit metadataOnly = new EvidenceHit("field-only", 1, "catalog/A#30-GEL",
                "营业厅资费说明",
                java.util.Map.of("product", "A", "region", "GE", "channel", "shop"),
                AS_OF, TOMORROW, TrustLevel.OFFICIAL);
        String answer = "营业厅价格为 30 GEL [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(metadataOnly), List.of(metadataOnly));

        assertThat(verification.verified()).isFalse();
    }

    @Test
    void decimalPointsAndDateHyphensAreNotSentenceBoundaries() {
        EvidenceHit precise = ReasoningFixtures.hit("precise",
                "价格 30.5 GEL，2026-06-01 生效");
        String answer = "价格 30.5 GEL，生效日期 2026-06-01 [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(precise), List.of(precise));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void fullWidthDigitsAndSpacingAreNormalizedBeforeComparison() {
        String answer = "A 套餐每月 ３０ GEL，含 100 GB 流量 [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void leadingZerosAndTrailingFractionalZerosAreTreatedAsTheSameNumber() {
        String answer = "合约 24 个月，价格 30.0 GEL，生效日期 2026-6-1 [e1]。";

        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(answer, List.of(SHOP_TARIFF), List.of(SHOP_TARIFF));

        assertThat(verification.verified()).isTrue();
    }

    @Test
    void citationNumbersAreNotTreatedAsAnswerNumbers() {
        // The marker [e2] contains the digit 2, which does not occur in either evidence text.
        String answer = "见资费说明 [e2]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(EXPERIENCE_NOTE), List.of(SHOP_TARIFF, EXPERIENCE_NOTE));

        assertThat(verification.verified()).isTrue();
        assertThat(verification.citations()).containsExactly(SHOP_TARIFF);
    }

    @Test
    void citationsAreReturnedInEligibleEvidenceOrder() {
        String answer = "官方资费 30 GEL [e2]，经验工单 40 GEL [e1]。";

        AnswerVerifier.Verification verification = AnswerVerifier.verify(answer,
                List.of(SHOP_TARIFF, EXPERIENCE_NOTE), List.of(SHOP_TARIFF, EXPERIENCE_NOTE));

        assertThat(verification.verified()).isTrue();
        // experience-note sorts before shop-tariff, so e1 is the experience note and e2 the tariff.
        assertThat(verification.citations()).containsExactly(SHOP_TARIFF, EXPERIENCE_NOTE);
    }

    private static boolean verified(String answer, EvidenceHit hit) {
        return AnswerVerifier.verify(answer, List.of(hit), List.of(hit)).verified();
    }
}
