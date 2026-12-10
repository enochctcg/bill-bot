-- 週期性支出（房租、房貸…）：每月自動產生一筆未轉帳項目
-- start_month 為第一個產生的月份（存該月 1 號），due_day 為每月繳費日（1 ~ 31，月份沒有那天就用月底）
CREATE TABLE recurring (
    id          BIGINT         NOT NULL AUTO_INCREMENT,
    chat_id     BIGINT         NOT NULL,
    owner_id    BIGINT         NOT NULL,
    note        VARCHAR(200)   NOT NULL,
    amount      DECIMAL(19, 2) NOT NULL,
    due_day     INT            NOT NULL,
    start_month DATE           NOT NULL,
    created_at  DATETIME(6)    NOT NULL,
    deleted     BIT(1)         NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE INDEX idx_recurring_chat ON recurring (chat_id);

-- 由週期性支出自動產生的項目會記下來源
ALTER TABLE entry ADD COLUMN recurring_id BIGINT;

CREATE INDEX idx_entry_recurring ON entry (recurring_id, billing_month);
