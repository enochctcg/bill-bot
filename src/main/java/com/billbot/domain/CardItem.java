package com.billbot.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

/** 信用卡帳單上的一筆：分期（每月一期）或單月的新增消費。 */
@Entity
@Table(name = "card_item", indexes = @Index(name = "idx_item_card", columnList = "cardId"))
public class CardItem {

    public enum Type { INSTALLMENT, CHARGE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long cardId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Type type;

    @Column(length = 200)
    private String note;

    /** 分期為每期金額，新增消費為該筆金額。 */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    /** 第 1 期所屬的帳單月份（存該月 1 號）。 */
    @Column(nullable = false)
    private LocalDate startMonth;

    @Column(nullable = false)
    private int totalPeriods;

    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private boolean deleted = false;

    protected CardItem() {
    }

    private CardItem(Long cardId, Type type, String note, BigDecimal amount, YearMonth startMonth, int totalPeriods, Long createdBy) {
        this.cardId = cardId;
        this.type = type;
        this.note = note;
        this.amount = amount;
        this.startMonth = startMonth.atDay(1);
        this.totalPeriods = totalPeriods;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    /** 分期：month 這期帳單是第 currentPeriod 期。 */
    public static CardItem installment(Long cardId, String note, BigDecimal perPeriod, int totalPeriods,
                                       int currentPeriod, YearMonth month, Long createdBy) {
        return new CardItem(cardId, Type.INSTALLMENT, note, perPeriod, month.minusMonths(currentPeriod - 1L),
                totalPeriods, createdBy);
    }

    /** 某期帳單的新增消費。 */
    public static CardItem charge(Long cardId, String note, BigDecimal amount, YearMonth month, Long createdBy) {
        return new CardItem(cardId, Type.CHARGE, note, amount, month, 1, createdBy);
    }

    public Long getId() { return id; }
    public Long getCardId() { return cardId; }
    public Type getType() { return type; }
    public String getNote() { return note; }
    public BigDecimal getAmount() { return amount; }
    public YearMonth getStartMonth() { return YearMonth.from(startMonth); }
    public int getTotalPeriods() { return totalPeriods; }
    public boolean isDeleted() { return deleted; }

    public boolean isInstallment() { return type == Type.INSTALLMENT; }

    /** 在 month 這期帳單是第幾期（可能 < 1 或 > 總期數，表示不在這期）。 */
    public int periodIn(YearMonth month) {
        return (int) ChronoUnit.MONTHS.between(getStartMonth(), month) + 1;
    }

    public boolean appliesTo(YearMonth month) {
        int p = periodIn(month);
        return p >= 1 && p <= totalPeriods;
    }

    public YearMonth getLastMonth() {
        return getStartMonth().plusMonths(totalPeriods - 1L);
    }

    /** 修改分期：month 這期帳單是第 currentPeriod 期。 */
    public void updateInstallment(String note, BigDecimal perPeriod, int totalPeriods, int currentPeriod, YearMonth month) {
        this.note = note;
        this.amount = perPeriod;
        this.totalPeriods = totalPeriods;
        this.startMonth = month.minusMonths(currentPeriod - 1L).atDay(1);
    }

    /** 修改消費的金額與說明。 */
    public void updateCharge(String note, BigDecimal amount) {
        this.note = note;
        this.amount = amount;
    }

    public void markDeleted() {
        this.deleted = true;
    }
}
