package com.billbot.domain;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 一筆記帳項目。屬於某個群組(chatId)裡的某個成員(ownerId)。 */
@Entity
@Table(name = "entry", indexes = @Index(name = "idx_entry_chat_owner", columnList = "chatId, ownerId"))
public class Entry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long chatId;

    @Column(nullable = false)
    private Long ownerId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(length = 200)
    private String note;

    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant updatedAt;

    @Column(nullable = false)
    private boolean deleted = false;

    /** 記帳月份，存該月 1 號；舊資料可能為 null。 */
    private LocalDate billingMonth;

    /** 繳費期限，可為 null（不設定）。 */
    private LocalDate dueDate;

    /** 由信用卡帳單自動產生時，記下來源卡片；一般項目為 null。 */
    private Long cardId;

    /** 由週期性支出自動產生時，記下來源；一般項目為 null。 */
    private Long recurringId;

    /** 是否已轉帳。 */
    @Column(nullable = false)
    private boolean paid = false;

    @Version
    private Long version;

    protected Entry() {
    }

    public Entry(Long chatId, Long ownerId, BigDecimal amount, String note, Long createdBy) {
        this(chatId, ownerId, amount, note, createdBy, null, null);
    }

    public Entry(Long chatId, Long ownerId, BigDecimal amount, String note, Long createdBy,
                 LocalDate billingMonth, LocalDate dueDate) {
        this.billingMonth = billingMonth == null ? null : billingMonth.withDayOfMonth(1);
        this.dueDate = dueDate;
        this.chatId = chatId;
        this.ownerId = ownerId;
        this.amount = amount;
        this.note = note;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public Long getOwnerId() { return ownerId; }
    public BigDecimal getAmount() { return amount; }
    public String getNote() { return note; }
    public Long getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public boolean isDeleted() { return deleted; }
    public boolean isPaid() { return paid; }
    public LocalDate getBillingMonth() { return billingMonth; }
    public LocalDate getDueDate() { return dueDate; }
    public Long getCardId() { return cardId; }
    public Long getRecurringId() { return recurringId; }

    public void linkCard(Long cardId) {
        this.cardId = cardId;
    }

    public void linkRecurring(Long recurringId) {
        this.recurringId = recurringId;
    }

    /** 週期性支出修改後，同步還沒轉帳的項目。 */
    public void syncRecurring(String note, BigDecimal amount, LocalDate dueDate) {
        this.note = note;
        this.amount = amount;
        this.dueDate = dueDate;
        this.updatedAt = Instant.now();
    }

    /** 最後變更時間：沒改過就是建立時間。 */
    public Instant getChangedAt() { return updatedAt != null ? updatedAt : createdAt; }

    public void setPaid(boolean paid) {
        this.paid = paid;
        this.updatedAt = Instant.now();
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
        this.updatedAt = Instant.now();
    }

    public void markDeleted() {
        this.deleted = true;
        this.updatedAt = Instant.now();
    }
}
