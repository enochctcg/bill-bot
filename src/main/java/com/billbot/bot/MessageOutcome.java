package com.billbot.bot;

import java.util.List;

/**
 * 處理一則文字訊息的結果：回覆一則訊息，並可順便改寫先前的訊息
 * （例如引導流程改用打字輸入後，把舊的流程畫面收起來）。
 */
public record MessageOutcome(Reply reply, List<Edit> edits) {

    public record Edit(long messageId, Reply reply) {
    }

    public static MessageOutcome of(Reply reply) {
        return new MessageOutcome(reply, List.of());
    }
}
