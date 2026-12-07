package com.billbot.telegram;

import com.billbot.bot.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

/** 用假的 Telegram server 檢查送出的 JSON 與解析回應。 */
class TelegramApiTest {

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, JsonNode> requests = new ConcurrentHashMap<>();
    private final Map<String, String> responses = new ConcurrentHashMap<>();
    private HttpServer server;
    private TelegramApi api;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String method = ex.getRequestURI().getPath().substring(1);
            requests.put(method, json.readTree(ex.getRequestBody()));
            String body = responses.getOrDefault(method, "{\"ok\":true,\"result\":true}");
            int status = body.contains("\"ok\":false") ? 400 : 200;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        api = new TelegramApi("http://127.0.0.1:" + server.getAddress().getPort(), 1, true);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void sendsInlineKeyboard() {
        responses.put("sendMessage", "{\"ok\":true,\"result\":{\"message_id\":7,\"chat\":{\"id\":-100,\"type\":\"group\"}}}");
        Reply r = Reply.withButtons("hi", List.of(List.of(new Reply.Button("A", "e:1"), new Reply.Button("B", "menu"))));
        assertThat(api.sendMessage(-100, r, 5L).messageId()).isEqualTo(7);

        JsonNode req = requests.get("sendMessage");
        assertThat(req.get("chat_id").asLong()).isEqualTo(-100);
        assertThat(req.at("/reply_parameters/message_id").asLong()).isEqualTo(5);
        assertThat(req.at("/reply_markup/inline_keyboard/0/0/text").asText()).isEqualTo("A");
        assertThat(req.at("/reply_markup/inline_keyboard/0/1/callback_data").asText()).isEqualTo("menu");
    }

    @Test
    void sendsHtmlParseModeOnlyForHtmlReplies() {
        responses.put("sendMessage", "{\"ok\":true,\"result\":{\"message_id\":9,\"chat\":{\"id\":-100,\"type\":\"group\"}}}");
        api.sendMessage(-100, Reply.htmlWithButtons("<b>1,000</b>", List.of(List.of(new Reply.Button("A", "menu")))), null);
        assertThat(requests.get("sendMessage").get("parse_mode").asText()).isEqualTo("HTML");

        api.editMessage(-100, 9, Reply.htmlWithButtons("<b>2</b>", List.of()));
        assertThat(requests.get("editMessageText").get("parse_mode").asText()).isEqualTo("HTML");

        api.sendMessage(-100, Reply.text("1 < 2"), null);
        assertThat(requests.get("sendMessage").has("parse_mode")).isFalse();
    }

    @Test
    void sendsForceReply() {
        responses.put("sendMessage", "{\"ok\":true,\"result\":{\"message_id\":8,\"chat\":{\"id\":-100,\"type\":\"group\"}}}");
        api.sendMessage(-100, Reply.prompt("輸入金額", "1000", true), null);
        JsonNode req = requests.get("sendMessage");
        assertThat(req.has("reply_parameters")).isFalse();
        assertThat(req.at("/reply_markup/force_reply").asBoolean()).isTrue();
        assertThat(req.at("/reply_markup/selective").asBoolean()).isTrue();
        assertThat(req.at("/reply_markup/input_field_placeholder").asText()).isEqualTo("1000");
    }

    @Test
    void editIgnoresNotModified() {
        responses.put("editMessageText", "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: message is not modified\"}");
        api.editMessage(-100, 7, Reply.withButtons("x", List.of(List.of(new Reply.Button("A", "menu")))));
        assertThat(requests.get("editMessageText").at("/reply_markup/inline_keyboard/0/0/callback_data").asText()).isEqualTo("menu");
    }

    @Test
    void parsesCallbackQueryAndAnswers() {
        responses.put("getUpdates", """
                {"ok":true,"result":[{"update_id":42,"callback_query":{"id":"cb1",
                 "from":{"id":2,"is_bot":false,"first_name":"Bob","username":"bob"},
                 "message":{"message_id":7,"chat":{"id":-100,"type":"supergroup"},"text":"menu"},
                 "data":"e:12"}}]}""");
        var updates = api.getUpdates(0, 1);
        assertThat(requests.get("getUpdates").get("allowed_updates").toString()).contains("callback_query");
        var q = updates.get(0).callbackQuery();
        assertThat(q.data()).isEqualTo("e:12");
        assertThat(q.from().displayName()).isEqualTo("Bob");
        assertThat(q.message().chat().id()).isEqualTo(-100);

        api.answerCallback("cb1", "ok", true);
        assertThat(requests.get("answerCallbackQuery").get("show_alert").asBoolean()).isTrue();
    }
}
