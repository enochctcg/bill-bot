package com.billbot.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class BankCardTest {

    @Test
    void dueDayAfterStatementDayIsSameMonth() {
        BankCard c = new BankCard(1L, 1L, "中信", 3, 18);
        YearMonth dec = YearMonth.of(2026, 12);
        assertThat(c.statementDate(dec)).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(c.dueDate(dec)).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    void dueDayBeforeStatementDayIsNextMonth() {
        BankCard c = new BankCard(1L, 1L, "國泰", 25, 10);
        assertThat(c.dueDate(YearMonth.of(2026, 12))).isEqualTo(LocalDate.of(2027, 1, 10));
    }

    @Test
    void shortMonthsUseLastDay() {
        BankCard c = new BankCard(1L, 1L, "台新", 31, 15);
        assertThat(c.statementDate(YearMonth.of(2027, 2))).isEqualTo(LocalDate.of(2027, 2, 28));
        BankCard d = new BankCard(1L, 1L, "玉山", 10, 30);
        assertThat(d.dueDate(YearMonth.of(2027, 2))).isEqualTo(LocalDate.of(2027, 2, 28));
    }

    @Test
    void statementDayItselfBelongsToThatStatement() {
        BankCard c = new BankCard(1L, 1L, "中信", 3, 18);
        assertThat(c.openMonth(LocalDate.of(2026, 12, 3))).isEqualTo(YearMonth.of(2026, 12));
        assertThat(c.openMonth(LocalDate.of(2026, 12, 4))).isEqualTo(YearMonth.of(2027, 1));
        assertThat(c.isClosed(YearMonth.of(2026, 12), LocalDate.of(2026, 12, 3))).isFalse();
        assertThat(c.isClosed(YearMonth.of(2026, 12), LocalDate.of(2026, 12, 4))).isTrue();
    }

    @Test
    void billNote() {
        assertThat(new BankCard(1L, 1L, "中信", 3, 18).billNote()).isEqualTo("中信卡費");
        assertThat(new BankCard(1L, 1L, "中信信用卡", 3, 18).billNote()).isEqualTo("中信信用卡費");
        assertThat(new BankCard(1L, 1L, "中信卡費", 3, 18).billNote()).isEqualTo("中信卡費");
    }

    @Test
    void installmentPeriods() {
        YearMonth dec = YearMonth.of(2026, 12);
        CardItem i = CardItem.installment(1L, "iPhone", new BigDecimal("2000"), 12, 3, dec, 1L);
        assertThat(i.getStartMonth()).isEqualTo(YearMonth.of(2026, 10));
        assertThat(i.periodIn(dec)).isEqualTo(3);
        assertThat(i.appliesTo(YearMonth.of(2026, 9))).isFalse();
        assertThat(i.appliesTo(YearMonth.of(2027, 9))).isTrue();   // 第 12 期
        assertThat(i.appliesTo(YearMonth.of(2027, 10))).isFalse();
        assertThat(i.getLastMonth()).isEqualTo(YearMonth.of(2027, 9));
    }
}
