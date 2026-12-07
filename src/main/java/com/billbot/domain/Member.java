package com.billbot.domain;

import jakarta.persistence.*;

/**
 * 群組內出現過的使用者。Telegram 無法用 @username 反查 user id，
 * 所以 bot 收到訊息時順便記下來，之後 /list @username 才查得到。
 */
@Entity
@Table(name = "bot_member",
        uniqueConstraints = @UniqueConstraint(name = "uk_member_chat_user", columnNames = {"chatId", "userId"}),
        indexes = @Index(name = "idx_member_chat_username", columnList = "chatId, usernameLower"))
public class Member {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long chatId;

    @Column(nullable = false)
    private Long userId;

    @Column(length = 64)
    private String username;

    @Column(length = 64)
    private String usernameLower;

    @Column(length = 128)
    private String displayName;

    protected Member() {
    }

    public Member(Long chatId, Long userId) {
        this.chatId = chatId;
        this.userId = userId;
    }

    public Long getChatId() { return chatId; }
    public Long getUserId() { return userId; }
    public String getUsername() { return username; }
    public String getDisplayName() { return displayName; }

    public void update(String username, String displayName) {
        this.username = username;
        this.usernameLower = username == null ? null : username.toLowerCase();
        this.displayName = displayName;
    }

    /** 顯示用名稱：優先顯示名字，沒有就用 @username。 */
    public String label() {
        if (displayName != null && !displayName.isBlank()) return displayName;
        if (username != null) return "@" + username;
        return "user" + userId;
    }
}
