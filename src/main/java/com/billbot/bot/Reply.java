package com.billbot.bot;

import java.util.List;

/**
 * bot 要送出的訊息（與 Telegram 格式無關）。
 *
 * @param keyboard   訊息下方的按鈕，每個內層 List 是一列；null 表示沒有按鈕
 * @param forceReply 不為 null 時，Telegram 會幫使用者開啟「回覆這則訊息」的輸入框
 */
public record Reply(String text, List<List<Button>> keyboard, ForceReply forceReply) {

    public record Button(String text, String data) {
    }

    /** selective=true 時只有被 @ 提到的人會自動跳出輸入框。 */
    public record ForceReply(String placeholder, boolean selective) {
    }

    public static Reply text(String text) {
        return new Reply(text, null, null);
    }

    public static Reply withButtons(String text, List<List<Button>> keyboard) {
        return new Reply(text, keyboard, null);
    }

    public static Reply prompt(String text, String placeholder, boolean selective) {
        return new Reply(text, null, new ForceReply(placeholder, selective));
    }
}
