package com.billbot.domain;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

/** 週期性支出（房租、房貸…）：從 startMonth 起每月自動產生一筆未轉帳項目，屬於設定的人。 */
@Entity
@Table(name = "recurring", indexes = @Index(name = "idx_recurring_chat", columnList = "chatId"))
public class Recurring {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long chatId;

    @Column(nullable = false)
    private Long ownerId;

    @Column(nullable = false, length = 200)
    private String note;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    /** 每月繳費日（1 ~ 31，月份沒有那天就用月底）。 */
    @Column(nullable = false)
    private int dueDay;

    /** 第一個產生的月份（存該月 1 號）。 */
    @Column(nullable = false)
    private LocalDate startMonth;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private boolean deleted = false;

    protected Recurring() {
    }

    public Recurring(Long chatId, Long ownerId, String note, BigDecimal amount, int dueDay, YearMonth startMonth) {
        this.chatId = chatId;
        this.ownerId = ownerId;
        this.note = note;
        this.amount = amount;
        this.dueDay = dueDay;
        this.startMonth = startMonth.atDay(1);
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public Long getOwnerId() { return ownerId; }
    public String getNote() { return note; }
    public BigDecimal getAmount() { return amount; }
    public int getDueDay() { return dueDay; }
    public YearMonth getStartMonth() { return YearMonth.from(startMonth); }
    public boolean isDeleted() { return deleted; }

    /** 某個月的繳費日。 */
    public LocalDate dueDate(YearMonth month) {
        return month.atDay(Math.min(dueDay, month.lengthOfMonth()));
    }

    public void update(String note, BigDecimal amount, int dueDay) {
        this.note = note;
        this.amount = amount;
        this.dueDay = dueDay;
    }

    public void markDeleted() {
        this.deleted = true;
    }
}
