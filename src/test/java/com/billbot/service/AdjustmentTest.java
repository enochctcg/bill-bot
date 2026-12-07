package com.billbot.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdjustmentTest {

    private static BigDecimal apply(String expr, String current) {
        return Adjustment.parse(expr).apply(new BigDecimal(current));
    }

    @Test
    void parsesAddSubtractSet() {
        assertThat(apply("+200", "1000")).isEqualByComparingTo("1200");
        assertThat(apply("-100", "1000")).isEqualByComparingTo("900");
        assertThat(apply("=1500", "1000")).isEqualByComparingTo("1500");
        assertThat(apply("1500", "1000")).isEqualByComparingTo("1500");
        assertThat(apply("+ 1,000.5", "1000")).isEqualByComparingTo("2000.5");
    }

    @Test
    void rejectsBadInput() {
        assertThatThrownBy(() -> Adjustment.parse("+abc")).isInstanceOf(BotException.class);
        assertThatThrownBy(() -> Adjustment.parse("+0")).isInstanceOf(BotException.class);
        assertThatThrownBy(() -> Adjustment.parse("")).isInstanceOf(BotException.class);
        assertThatThrownBy(() -> Amounts.parsePositive("1.234")).isInstanceOf(BotException.class);
        assertThatThrownBy(() -> Amounts.parsePositive("1,00")).isInstanceOf(BotException.class);
    }

    @Test
    void formatsAmounts() {
        assertThat(Amounts.format(new BigDecimal("1000.00"))).isEqualTo("1,000");
        assertThat(Amounts.format(new BigDecimal("99.50"))).isEqualTo("99.5");
        assertThat(Amounts.format(new BigDecimal("1E+3"))).isEqualTo("1,000");
    }
}
