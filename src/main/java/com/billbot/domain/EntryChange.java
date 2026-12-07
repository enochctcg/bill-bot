package com.billbot.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;

/** 修改紀錄：誰在什麼時候把哪一筆從多少改成多少。 */
@Entity
@Table(name = "entry_change", indexes = @Index(name = "idx_change_entry", columnList = "entryId"))
public class EntryChange {

    public enum Type { CREATE, ADD, SUBTRACT, SET, DELETE, PAID, UNPAID }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long entryId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Type type;

    @Column(precision = 19, scale = 2)
    private BigDecimal amountBefore;

    @Column(precision = 19, scale = 2)
    private BigDecimal amountAfter;

    @Column(nullable = false)
    private Long changedBy;

    @Column(nullable = false)
    private Instant changedAt;

    protected EntryChange() {
    }

    public EntryChange(Long entryId, Type type, BigDecimal before, BigDecimal after, Long changedBy) {
        this.entryId = entryId;
        this.type = type;
        this.amountBefore = before;
        this.amountAfter = after;
        this.changedBy = changedBy;
        this.changedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getEntryId() { return entryId; }
    public Type getType() { return type; }
    public BigDecimal getBefore() { return amountBefore; }
    public BigDecimal getAfter() { return amountAfter; }
    public Long getChangedBy() { return changedBy; }
    public Instant getChangedAt() { return changedAt; }
}
