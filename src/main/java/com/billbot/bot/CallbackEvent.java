package com.billbot.bot;

/** 使用者按下按鈕。messageId 是按鈕所在的那則訊息。 */
public record CallbackEvent(long chatId, long messageId, long fromId, String fromUsername, String fromName, String data) {
}
