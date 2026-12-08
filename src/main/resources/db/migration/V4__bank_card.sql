-- 銀行卡（每人各自設定）：結帳日、繳費期限都是「每月幾號」
CREATE TABLE bank_card (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    chat_id       BIGINT      NOT NULL,
    owner_id      BIGINT      NOT NULL,
    name          VARCHAR(50) NOT NULL,
    statement_day INT         NOT NULL,
    due_day       INT         NOT NULL,
    deleted       BIT(1)      NOT NULL DEFAULT 0,
    created_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id)
);

CREATE INDEX idx_card_chat_owner ON bank_card (chat_id, owner_id);

-- 銀行卡的帳單項目：分期（INSTALLMENT）或單月新增消費（CHARGE，total_periods = 1）
-- start_month 為第 1 期所屬的帳單月份（存該月 1 號）
CREATE TABLE card_item (
    id            BIGINT         NOT NULL AUTO_INCREMENT,
    card_id       BIGINT         NOT NULL,
    type          VARCHAR(16)    NOT NULL,
    note          VARCHAR(200),
    amount        DECIMAL(19, 2) NOT NULL,
    start_month   DATE           NOT NULL,
    total_periods INT            NOT NULL,
    created_by    BIGINT         NOT NULL,
    created_at    DATETIME(6)    NOT NULL,
    deleted       BIT(1)         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT fk_item_card FOREIGN KEY (card_id) REFERENCES bank_card (id)
);

CREATE INDEX idx_item_card ON card_item (card_id);

-- 由銀行卡帳單自動產生的項目會記下來源卡片
ALTER TABLE entry ADD COLUMN card_id BIGINT;

CREATE INDEX idx_entry_card ON entry (card_id, billing_month);
