-- 記帳月份（存該月 1 號）與繳費期限
ALTER TABLE entry ADD COLUMN billing_month DATE;
ALTER TABLE entry ADD COLUMN due_date DATE;

-- 「記一筆」引導流程的暫存草稿，送出或取消後刪除
CREATE TABLE entry_draft (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    chat_id       BIGINT       NOT NULL,
    user_id       BIGINT       NOT NULL,
    step          VARCHAR(16)  NOT NULL,
    billing_month DATE,
    item          VARCHAR(200),
    amount        DECIMAL(19, 2),
    amount_text   VARCHAR(20),
    due_date      DATE,
    due_set       BIT(1)       NOT NULL DEFAULT 0,
    calendar_year_month VARCHAR(7),
    message_id    BIGINT,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    PRIMARY KEY (id)
);

CREATE INDEX idx_draft_created ON entry_draft (created_at);

-- 手動匯入的資料 version 可能是 NULL，JPA 會把它誤判為新資料而無法更新/刪除
UPDATE entry SET version = 0 WHERE version IS NULL;
