package com.billbot.service;

/** 可以直接回覆給使用者看的錯誤訊息。 */
public class BotException extends RuntimeException {
    public BotException(String message) {
        super(message);
    }
}
