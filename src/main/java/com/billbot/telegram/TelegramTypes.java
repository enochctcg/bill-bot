package com.billbot.telegram;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Telegram Bot API 用到的最小欄位集合。 */
public final class TelegramTypes {

    private TelegramTypes() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ApiResponse<T>(boolean ok, T result, String description) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Update(long updateId, Message message, CallbackQuery callbackQuery) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CallbackQuery(String id, User from, Message message, String data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Message(long messageId, User from, Chat chat, String text, Message replyToMessage) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record User(long id, boolean isBot, String firstName, String lastName, String username) {
        public String displayName() {
            String name = firstName == null ? "" : firstName;
            if (lastName != null && !lastName.isBlank()) name = name + " " + lastName;
            return name.isBlank() ? null : name;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Chat(long id, String type, String title) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record BotCommand(String command, String description) {
    }

    public static List<BotCommand> commands() {
        return List.of(
                new BotCommand("menu", "開啟按鈕選單"),
                new BotCommand("add", "新增單筆支付；快速：/add 1000 午餐"),
                new BotCommand("fixed", "週期性支出：房租、房貸每月自動產生"),
                new BotCommand("list", "列出未轉帳項目：/list @某人"),
                new BotCommand("total", "未轉帳/已轉帳合計：/total @某人"),
                new BotCommand("all", "群組每個人的合計"),
                new BotCommand("edit", "調整：/edit 編號 +200 / -100 / =1500"),
                new BotCommand("paid", "標記已轉帳：/paid 編號"),
                new BotCommand("unpaid", "改回未轉帳：/unpaid 編號"),
                new BotCommand("del", "刪除：/del 編號"),
                new BotCommand("history", "修改紀錄：/history 編號"),
                new BotCommand("help", "說明"));
    }
}
