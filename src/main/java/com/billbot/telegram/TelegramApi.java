package com.billbot.telegram;

import com.billbot.bot.Reply;
import com.billbot.telegram.TelegramTypes.ApiResponse;
import com.billbot.telegram.TelegramTypes.Message;
import com.billbot.telegram.TelegramTypes.Update;
import com.billbot.telegram.TelegramTypes.User;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 直接呼叫 Telegram Bot HTTP API（https://core.telegram.org/bots/api）。 */
public class TelegramApi {

    private final RestClient http;

    public TelegramApi(String token, int pollTimeoutSeconds) {
        this("https://api.telegram.org/bot" + token, pollTimeoutSeconds, true);
    }

    /** 測試用：指向假的 Telegram server。 */
    TelegramApi(String baseUrl, int pollTimeoutSeconds, boolean unused) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        // long polling 會掛住 pollTimeoutSeconds 秒，讀取逾時要比它長
        factory.setReadTimeout(Duration.ofSeconds(pollTimeoutSeconds + 15L));
        this.http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    public User getMe() {
        return post("/getMe", Map.of(), new ParameterizedTypeReference<ApiResponse<User>>() {
        }).result();
    }

    public List<Update> getUpdates(long offset, int timeoutSeconds) {
        ApiResponse<List<Update>> res = post("/getUpdates",
                Map.of("offset", offset, "timeout", timeoutSeconds,
                        "allowed_updates", List.of("message", "callback_query")),
                new ParameterizedTypeReference<>() {
                });
        return res.result() == null ? List.of() : res.result();
    }

    /** replyToMessageId 為 null 時不引用任何訊息。 */
    public Message sendMessage(long chatId, Reply reply, Long replyToMessageId) {
        Map<String, Object> body = new HashMap<>();
        body.put("chat_id", chatId);
        body.put("text", reply.text());
        if (reply.html()) body.put("parse_mode", "HTML");
        if (replyToMessageId != null) {
            body.put("reply_parameters", Map.of("message_id", replyToMessageId, "allow_sending_without_reply", true));
        }
        Object markup = markup(reply);
        if (markup != null) body.put("reply_markup", markup);
        return post("/sendMessage", body, new ParameterizedTypeReference<ApiResponse<Message>>() {
        }).result();
    }

    /** 把按鈕所在的訊息改成新的畫面。 */
    public void editMessage(long chatId, long messageId, Reply reply) {
        Map<String, Object> body = new HashMap<>();
        body.put("chat_id", chatId);
        body.put("message_id", messageId);
        body.put("text", reply.text());
        if (reply.html()) body.put("parse_mode", "HTML");
        body.put("reply_markup", Map.of("inline_keyboard", reply.keyboard() == null ? List.of() : buttons(reply)));
        try {
            post("/editMessageText", body, new ParameterizedTypeReference<ApiResponse<Object>>() {
            });
        } catch (HttpClientErrorException e) {
            // 內容沒變（例如重複按同一個按鈕）Telegram 會回 400，可忽略
            if (!e.getResponseBodyAsString().contains("message is not modified")) throw e;
        }
    }

    public void answerCallback(String callbackId, String text, boolean alert) {
        Map<String, Object> body = new HashMap<>();
        body.put("callback_query_id", callbackId);
        if (text != null) {
            body.put("text", text);
            body.put("show_alert", alert);
        }
        post("/answerCallbackQuery", body, new ParameterizedTypeReference<ApiResponse<Object>>() {
        });
    }

    public void setMyCommands() {
        post("/setMyCommands", Map.of("commands", TelegramTypes.commands()),
                new ParameterizedTypeReference<ApiResponse<Object>>() {
                });
    }

    private static Object markup(Reply reply) {
        if (reply.forceReply() != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("force_reply", true);
            m.put("selective", reply.forceReply().selective());
            if (reply.forceReply().placeholder() != null) {
                m.put("input_field_placeholder", reply.forceReply().placeholder());
            }
            return m;
        }
        if (reply.keyboard() != null) return Map.of("inline_keyboard", buttons(reply));
        return null;
    }

    private static List<List<Map<String, String>>> buttons(Reply reply) {
        return reply.keyboard().stream()
                .map(row -> row.stream()
                        .map(b -> Map.of("text", b.text(), "callback_data", b.data()))
                        .toList())
                .toList();
    }

    private <T> ApiResponse<T> post(String method, Object body, ParameterizedTypeReference<ApiResponse<T>> type) {
        ApiResponse<T> res = http.post().uri(method)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(type);
        if (res == null || !res.ok()) {
            throw new IllegalStateException("Telegram " + method + " 失敗：" + (res == null ? "空回應" : res.description()));
        }
        return res;
    }
}
