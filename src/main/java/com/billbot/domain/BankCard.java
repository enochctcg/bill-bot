package com.billbot.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * 某個成員的一張信用卡 / 信用卡。結帳日與繳費期限都是「每月幾號」，
 * 繳費期限若不晚於結帳日，就算在結帳的下個月。
 *
 * <p>「帳單月份」M 指在 M 月結帳日出的那期帳單。
 */
@Entity
@Table(name = "bank_card", indexes = @Index(name = "idx_card_chat_owner", columnList = "chatId, ownerId"))
public class BankCard {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long chatId;

    @Column(nullable = false)
    private Long ownerId;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false)
    private int statementDay;

    @Column(nullable = false)
    private int dueDay;

    @Column(nullable = false)
    private boolean deleted = false;

    /** 公開：群組其他成員也能查看這張卡的帳單明細；不公開：只有本人。 */
    @Column(nullable = false)
    private boolean publicCard = true;

    @Column(nullable = false)
    private Instant createdAt;

    protected BankCard() {
    }

    public BankCard(Long chatId, Long ownerId, String name, int statementDay, int dueDay) {
        this.chatId = chatId;
        this.ownerId = ownerId;
        this.name = name;
        this.statementDay = statementDay;
        this.dueDay = dueDay;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public Long getOwnerId() { return ownerId; }
    public String getName() { return name; }
    public int getStatementDay() { return statementDay; }
    public int getDueDay() { return dueDay; }
    public boolean isDeleted() { return deleted; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isPublicCard() { return publicCard; }

    public void setPublicCard(boolean publicCard) {
        this.publicCard = publicCard;
    }

    /** viewerId 能不能看這張卡的明細。 */
    public boolean viewableBy(long viewerId) {
        return publicCard || ownerId == viewerId;
    }

    public void setDays(int statementDay, int dueDay) {
        this.statementDay = statementDay;
        this.dueDay = dueDay;
    }

    public void markDeleted() {
        this.deleted = true;
    }

    /** 帳單月份 month 的結帳日（月份天數不足時用月底）。 */
    public LocalDate statementDate(YearMonth month) {
        return month.atDay(Math.min(statementDay, month.lengthOfMonth()));
    }

    /** 帳單月份 month 的繳費期限。 */
    public LocalDate dueDate(YearMonth month) {
        YearMonth m = dueDay > statementDay ? month : month.plusMonths(1);
        return m.atDay(Math.min(dueDay, m.lengthOfMonth()));
    }

    /** 今天的消費會算進哪一期帳單：結帳日當天仍算本期，過了就算下一期。 */
    public YearMonth openMonth(LocalDate today) {
        YearMonth m = YearMonth.from(today);
        return today.isAfter(statementDate(m)) ? m.plusMonths(1) : m;
    }

    /** 某期帳單是否已結帳（過了結帳日）。 */
    public boolean isClosed(YearMonth month, LocalDate today) {
        return today.isAfter(statementDate(month));
    }

    /** 自動產生的帳單項目名稱：中信 → 中信卡費、中信信用卡 → 中信信用卡費。 */
    public String billNote() {
        if (name.endsWith("卡費")) return name;
        return name.endsWith("卡") ? name + "費" : name + "卡費";
    }
}
