-- 銀行卡是否公開給群組其他成員查看（預設公開，與先前行為相同）
ALTER TABLE bank_card ADD COLUMN public_card BIT(1) NOT NULL DEFAULT 1;
