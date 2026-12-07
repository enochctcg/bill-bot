package com.billbot.domain;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 「記一筆」引導流程的草稿：月份 → 項目 → 金額 → 繳費期限 → 確認。 */
@Entity
@Table(name = "entry_draft")
public class EntryDraft {

    public enum Step { MONTH, ITEM, AMOUNT, DUE, CONFIRM }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long chatId;

    /** 發起人，也是這筆項目的提交人；只有他能操作這個流程。 */
    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Step step = Step.MONTH;

    private LocalDate billingMonth;

    @Column(length = 200)
    private String item;

    /** 已確定的金額。 */
    @Column(precision = 19, scale = 2)
    private BigDecimal amount;

    /** 數字鍵盤輸入中的金額（純數字字串），按「確定」後才寫入 amount。 */
    @Column(length = 20)
    private String amountText;

    private LocalDate dueDate;

    /** 是否已選過繳費期限（選「不設定」時 dueDate 為 null 但 dueSet 為 true）。 */
    @Column(nullable = false)
    private boolean dueSet = false;

    /** 繳費期限日曆目前顯示的月份（yyyy-MM）。 */
    @Column(length = 7)
    private String calendarYearMonth;

    /** 流程畫面所在的訊息，打字輸入後用來把舊畫面收起來。 */
    private Long messageId;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected EntryDraft() {
    }

    public EntryDraft(Long chatId, Long userId) {
        this.chatId = chatId;
        this.userId = userId;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public Long getUserId() { return userId; }
    public Step getStep() { return step; }
    public LocalDate getBillingMonth() { return billingMonth; }
    public String getItem() { return item; }
    public BigDecimal getAmount() { return amount; }
    public String getAmountText() { return amountText == null ? "" : amountText; }
    public LocalDate getDueDate() { return dueDate; }
    public boolean isDueSet() { return dueSet; }
    public String getCalendarYearMonth() { return calendarYearMonth; }
    public Long getMessageId() { return messageId; }

    public void setStep(Step step) { this.step = step; }
    public void setBillingMonth(LocalDate month) { this.billingMonth = month == null ? null : month.withDayOfMonth(1); }
    public void setItem(String item) { this.item = item; }
    public void setAmountText(String amountText) { this.amountText = amountText; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public void setCalendarYearMonth(String ym) { this.calendarYearMonth = ym; }
    public void setMessageId(Long messageId) { this.messageId = messageId; }

    public void setDue(LocalDate dueDate) {
        this.dueDate = dueDate;
        this.dueSet = true;
    }

    /** 下一個還沒填的步驟；都填好了就是確認。 */
    public Step nextMissing() {
        if (billingMonth == null) return Step.MONTH;
        if (item == null) return Step.ITEM;
        if (amount == null) return Step.AMOUNT;
        if (!dueSet) return Step.DUE;
        return Step.CONFIRM;
    }
}
