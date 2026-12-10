package com.billbot.bot;

import java.util.List;

/**
 * bot 要送出的訊息（與 Telegram 格式無關）。
 *
 * @param keyboard   訊息下方的按鈕，每個內層 List 是一列；null 表示沒有按鈕
 * @param forceReply 不為 null 時，Telegram 會幫使用者開啟「回覆這則訊息」的輸入框
 * @param html       true 時 text 是 Telegram HTML（可用 &lt;b&gt; 等標籤，使用者輸入的內容必須先跳脫）
 */
public record Reply(String text, List<List<Button>> keyboard, ForceReply forceReply, boolean html) {

    public record Button(String text, String data) {
    }

    /** selective=true 時只有被 @ 提到的人會自動跳出輸入框。 */
    public record ForceReply(String placeholder, boolean selective) {
    }

    public static Reply text(String text) {
        return new Reply(text, null, null, false);
    }

    public static Reply withButtons(String text, List<List<Button>> keyboard) {
        return new Reply(text, keyboard, null, false);
    }

    /** text 為 Telegram HTML。 */
    public static Reply htmlWithButtons(String html, List<List<Button>> keyboard) {
        return new Reply(html, keyboard, null, true);
    }

    public static Reply prompt(String text, String placeholder, boolean selective) {
        return new Reply(text, null, new ForceReply(placeholder, selective), false);
    }

    /** 畫面編號，放在每個畫面的最前面，例：〔A1〕。對照表見 README「畫面編號」。 */
    public static String page(String code) {
        return "〔" + code + "〕";
    }

    /** 跳脫 HTML 特殊字元，用在使用者輸入的內容（項目名稱、名字）。 */
    public static String escape(String s) {
        return s == null ? null : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
