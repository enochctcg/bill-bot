-- 初始資料表。之後要改結構請新增 V2__xxx.sql，不要修改已套用的檔案。

CREATE TABLE entry (
    id         BIGINT         NOT NULL AUTO_INCREMENT,
    chat_id    BIGINT         NOT NULL,
    owner_id   BIGINT         NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL,
    note       VARCHAR(200),
    created_by BIGINT         NOT NULL,
    created_at DATETIME(6)    NOT NULL,
    updated_at DATETIME(6),
    deleted    BIT(1)         NOT NULL DEFAULT 0,
    version    BIGINT,
    PRIMARY KEY (id)
);

CREATE INDEX idx_entry_chat_owner ON entry (chat_id, owner_id);

CREATE TABLE entry_change (
    id            BIGINT         NOT NULL AUTO_INCREMENT,
    entry_id      BIGINT         NOT NULL,
    type          VARCHAR(16)    NOT NULL,
    amount_before DECIMAL(19, 2),
    amount_after  DECIMAL(19, 2),
    changed_by    BIGINT         NOT NULL,
    changed_at    DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_change_entry FOREIGN KEY (entry_id) REFERENCES entry (id)
);

CREATE INDEX idx_change_entry ON entry_change (entry_id);

CREATE TABLE bot_member (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    chat_id        BIGINT       NOT NULL,
    user_id        BIGINT       NOT NULL,
    username       VARCHAR(64),
    username_lower VARCHAR(64),
    display_name   VARCHAR(128),
    PRIMARY KEY (id),
    CONSTRAINT uk_member_chat_user UNIQUE (chat_id, user_id)
);

CREATE INDEX idx_member_chat_username ON bot_member (chat_id, username_lower);
