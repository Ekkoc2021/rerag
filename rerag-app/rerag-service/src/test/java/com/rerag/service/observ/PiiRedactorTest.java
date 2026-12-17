package com.rerag.service.observ;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PiiRedactorTest {

    @Test
    void masksEmailFirstThenIdCardsThenMobiles() {
        String text = "邮箱 alice@example.com 手机 13800138000，"
                + "18 位证件 110101199003071234，15 位证件 110101900307123";

        assertThat(PiiRedactor.redact(text))
                .doesNotContain("alice@example.com", "13800138000", "110101199003071234",
                        "110101900307123")
                .contains("[邮箱]", "[手机号]", "[证件号]");
    }

    @Test
    void leavesOrdinaryLongNumbersAlone() {
        String text = "订单 138001380001，编号 1234567890123456，价格 30 GEL，年份 2026";

        assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @Test
    void masksMobilesWithOptionalCountryCodeAndCommonSeparators() {
        assertThat(PiiRedactor.redact("+86 138 0013 8000")).isEqualTo("[手机号]");
        assertThat(PiiRedactor.redact("+86-138-0013-8000")).isEqualTo("[手机号]");
        assertThat(PiiRedactor.redact("8613800138000")).isEqualTo("[手机号]");
        assertThat(PiiRedactor.redact("138-0013-8000")).isEqualTo("[手机号]");
        assertThat(PiiRedactor.redact("138 0013 8000")).isEqualTo("[手机号]");
        assertThat(PiiRedactor.redact("电话 138-0013-8000，")).isEqualTo("电话 [手机号]，");
    }

    @Test
    void mobileBoundaryIsAsciiAlphanumeric() {
        assertThat(PiiRedactor.redact("ORDER13800138000X")).isEqualTo("ORDER13800138000X");
        assertThat(PiiRedactor.redact("13800138000X")).isEqualTo("13800138000X");
        assertThat(PiiRedactor.redact("X13800138000")).isEqualTo("X13800138000");
        assertThat(PiiRedactor.redact("订单13800138000")).isEqualTo("订单[手机号]");
    }

    @Test
    void handlesNullWithoutCreatingPii() {
        assertThat(PiiRedactor.redact(null)).isEmpty();
    }
}
