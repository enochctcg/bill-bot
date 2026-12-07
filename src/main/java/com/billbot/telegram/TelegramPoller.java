package com.billbot.telegram;

import com.billbot.bot.CallbackEvent;
import com.billbot.bot.CallbackHandler;
import com.billbot.bot.CallbackResult;
import com.billbot.bot.CommandHandler;
import com.billbot.bot.IncomingMessage;
import com.billbot.bot.MessageOutcome;
import com.billbot.telegram.TelegramTypes.CallbackQuery;
import com.billbot.telegram.TelegramTypes.Message;
import com.billbot.telegram.TelegramTypes.Update;
import com.billbot.telegram.TelegramTypes.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** 用 long polling 收訊息，不需要公開網址；有設定 token 才會啟動。 */
@Component
@ConditionalOnExpression("!'${telegram.bot.token:}'.isBlank()")
public class TelegramPoller implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TelegramPoller.class);

    private final TelegramApi api;
    private final CommandHandler handler;
    private final CallbackHandler callbacks;
    private volatile long botId;
    private final int pollTimeout;
    private volatile boolean running;
    private Thread thread;

    public TelegramPoller(@Value("${telegram.bot.token}") String token,
                          @Value("${telegram.bot.poll-timeout-seconds:30}") int pollTimeout,
                          CommandHandler handler,
                          CallbackHandler callbacks) {
        this.api = new TelegramApi(token, pollTimeout);
        this.handler = handler;
        this.callbacks = callbacks;
        this.pollTimeout = pollTimeout;
    }

    @Override
    public void start() {
        // 取得 bot 自己的 id，用來判斷使用者是不是在回覆「本 bot」的輸入提示
        User me = api.getMe();
        botId = me.id();
        log.info("登入為 @{}", me.username());
        try {
            api.setMyCommands();
        } catch (Exception e) {
            log.warn("設定指令選單失敗（不影響運作）：{}", e.getMessage());
        }
        running = true;
        thread = Thread.ofPlatform().name("telegram-poller").start(this::loop);
        log.info("Telegram bot 已啟動，開始接收訊息");
    }

    private void loop() {
        long offset = 0;
        while (running) {
            try {
                for (Update u : api.getUpdates(offset, pollTimeout)) {
                    offset = u.updateId() + 1;
                    process(u);
                }
            } catch (Exception e) {
                if (!running) break;
                log.warn("取得訊息失敗，5 秒後重試：{}", e.getMessage());
                sleep(5000);
            }
        }
    }

    private void process(Update u) {
        if (u.callbackQuery() != null) {
            processCallback(u.callbackQuery());
            return;
        }
        Message m = u.message();
        if (m == null || m.from() == null || m.text() == null) return;
        try {
            User from = m.from();
            User replyTo = m.replyToMessage() == null ? null : m.replyToMessage().from();
            IncomingMessage msg = new IncomingMessage(
                    m.chat().id(), m.chat().type(),
                    from.id(), from.username(), from.displayName(),
                    m.text(),
                    replyTo == null ? null : replyTo.id(),
                    replyTo == null ? null : replyTo.username(),
                    replyTo == null ? null : replyTo.displayName(),
                    replyTo != null && replyTo.isBot(),
                    replyTo != null && replyTo.id() == botId ? m.replyToMessage().text() : null);
            Optional<MessageOutcome> outcome = handler.process(msg);
            if (outcome.isPresent()) {
                api.sendMessage(m.chat().id(), outcome.get().reply(), m.messageId());
                for (MessageOutcome.Edit edit : outcome.get().edits()) {
                    try {
                        api.editMessage(m.chat().id(), edit.messageId(), edit.reply());
                    } catch (Exception e) {
                        log.debug("改寫舊訊息失敗（可能已被刪除）：{}", e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            // 單則訊息出錯不能讓整個 bot 停掉
            log.error("處理訊息失敗 update={}", u.updateId(), e);
        }
    }

    private void processCallback(CallbackQuery q) {
        try {
            if (q.message() == null || q.data() == null) {
                api.answerCallback(q.id(), "這個按鈕已失效，請重新開啟 /menu", true);
                return;
            }
            long chatId = q.message().chat().id();
            long messageId = q.message().messageId();
            CallbackResult r = callbacks.handle(new CallbackEvent(chatId, messageId,
                    q.from().id(), q.from().username(), q.from().displayName(), q.data()));
            // 一定要先回應 callback，否則使用者的按鈕會一直轉圈
            api.answerCallback(q.id(), r.toast(), r.alert());
            if (r.edit() != null) api.editMessage(chatId, messageId, r.edit());
            if (r.send() != null) api.sendMessage(chatId, r.send(), null);
        } catch (Exception e) {
            log.error("處理按鈕失敗 data={}", q.data(), e);
            try {
                api.answerCallback(q.id(), "處理失敗，請稍後再試", true);
            } catch (Exception ignored) {
                // 可能已經回應過了
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
