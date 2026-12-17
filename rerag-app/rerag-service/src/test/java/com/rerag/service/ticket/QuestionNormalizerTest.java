package com.rerag.service.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class QuestionNormalizerTest {

    @Test
    void appliesNfkcTrimWhitespaceCollapseAndAsciiLowercase() {
        assertThat(QuestionNormalizer.normalize("  ＷｉＦｉ \t 无法\n连接  "))
                .isEqualTo("wifi 无法 连接");
    }

    @Test
    void preservesNonAsciiCase() {
        assertThat(QuestionNormalizer.normalize("Ölçüm SORUNU Ä"))
                .isEqualTo("Ölçüm sorunu Ä");
    }

    @Test
    void nullBecomesEmpty() {
        assertThat(QuestionNormalizer.normalize(null)).isEmpty();
    }
}
