package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CharBasedTokenEstimatorTest {

    private final CharBasedTokenEstimator estimator = new CharBasedTokenEstimator();

    @Test
    void countsCjkCharactersAsOneTokenEach() {
        assertThat(estimator.estimate("套餐价格")).isEqualTo(4);
    }

    @Test
    void countsAsciiRunsAsOneTokenPerFourCharactersRoundedUp() {
        assertThat(estimator.estimate("30")).isEqualTo(1);
        assertThat(estimator.estimate("abcd")).isEqualTo(1);
        assertThat(estimator.estimate("abcde")).isEqualTo(2);
        assertThat(estimator.estimate("30 GEL")).isEqualTo(2);
    }

    @Test
    void mixesAsciiRunsAndNonAsciiCharacters() {
        assertThat(estimator.estimate("套餐A价格")).isEqualTo(5);
    }

    @Test
    void nullAndEmptyAreZero() {
        assertThat(estimator.estimate(null)).isZero();
        assertThat(estimator.estimate("")).isZero();
    }
}
