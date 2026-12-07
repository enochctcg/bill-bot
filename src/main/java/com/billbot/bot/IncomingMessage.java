package com.billbot.bot;

/**
 * 與 Telegram 格式無關的訊息，方便測試。
 * replyTo* 是被回覆的那則訊息的作者（可能為 null）；
 * replyToBotText 只有在回覆「本 bot」的訊息時才有值，用來辨識是不是在回答 bot 的輸入提示。
 */
public record IncomingMessage(
        long chatId,
        String chatType,
        long fromId,
        String fromUsername,
        String fromName,
        String text,
        Long replyToUserId,
        String replyToUsername,
        String replyToName,
        boolean replyToIsBot,
        String replyToBotText) {
}
