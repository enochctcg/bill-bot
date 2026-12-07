-- 新增「已轉帳」狀態
ALTER TABLE entry ADD COLUMN paid BIT(1) NOT NULL DEFAULT 0;

CREATE INDEX idx_entry_chat_paid ON entry (chat_id, paid);
