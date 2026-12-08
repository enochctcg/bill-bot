package com.billbot;

import com.billbot.bot.CommandHandler;
import com.billbot.bot.IncomingMessage;
import com.billbot.bot.Reply;
import com.billbot.domain.EntryChangeRepository;
import com.billbot.domain.EntryRepository;
import com.billbot.domain.MemberRepository;
import com.billbot.telegram.TelegramPoller;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/** 模擬群組裡 A 記帳、B 查詢並編輯 A 的項目。 */
@SpringBootTest
class BillBotFlowTest {

    static final long GROUP = -100L;
    static final long OTHER_GROUP = -200L;
    static final long ALICE = 1L;
    static final long BOB = 2L;
    static final String THIS_MONTH = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Taipei"))
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM"));

    @Autowired CommandHandler handler;
    @Autowired EntryRepository entries;
    @Autowired EntryChangeRepository changes;
    @Autowired MemberRepository members;
    @Autowired ApplicationContext context;

    @BeforeEach
    void clean() {
        changes.deleteAll();
        entries.deleteAll();
        members.deleteAll();
    }

    private String say(long chat, long user, String text) {
        return say(chat, user, text, null);
    }

    private String say(long chat, long user, String text, Long replyTo) {
        IncomingMessage msg = new IncomingMessage(chat, "supergroup", user, name(user), cap(name(user)), text,
                replyTo, replyTo == null ? null : name(replyTo), replyTo == null ? null : cap(name(replyTo)), false, null);
        return handler.handle(msg).map(Reply::text).orElse(null);
    }

    private static String name(long user) {
        return user == ALICE ? "alice" : "bob";
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private long lastEntryId() {
        return entries.findAll().stream().mapToLong(e -> e.getId()).max().orElseThrow();
    }

    @Test
    void pollerNotStartedWithoutToken() {
        assertThat(context.getBeanNamesForType(TelegramPoller.class)).isEmpty();
    }

    @Test
    void aliceAddsAndBobEditsHerEntries() {
        String added = say(GROUP, ALICE, "/add@BillBot 1000 午餐");
        long id = lastEntryId();
        // 格式：提交人 項目 金額 已轉帳 變更時間
        assertThat(added).contains("已記錄 #" + id, "提交人：Alice", "月份：" + THIS_MONTH, "項目：午餐", "金額：1,000",
                "繳費期限：-", "已轉帳：❌", "變更時間：");
        say(GROUP, ALICE, "/add 250");

        // B 用 @username 查 A 的項目
        String list = say(GROUP, BOB, "/list @Alice");
        assertThat(list).contains("📋 <b>Alice</b>", "❌ 未轉帳｜2 筆｜合計 <b>1,250</b>",
                "📌 <b>午餐</b>（" + THIS_MONTH + "）\n　💰 <b>1,000</b> 元・📅 無期限",
                "<b>-</b>（" + THIS_MONTH + "）\n　💰 <b>250</b> 元・📅 無期限");

        // B 也可以回覆 A 的訊息來查
        assertThat(say(GROUP, BOB, "/list", ALICE)).contains("<b>Alice</b>", "❌ 未轉帳");
        // 自己沒有項目
        assertThat(say(GROUP, BOB, "/list")).contains("Bob 沒有未轉帳的項目");

        // B 只能查看，不能編輯 A 的項目
        assertThat(say(GROUP, BOB, "/edit " + id + " +200")).contains("這是 Alice 的項目，只有本人可以編輯");
        assertThat(say(GROUP, BOB, "/del " + id)).contains("只有本人可以編輯");

        // A 自己增減
        assertThat(say(GROUP, ALICE, "/edit " + id + " +200")).contains("已修改 #" + id + "：1,000 → 1,200", "修改者：Alice", "金額：1,200");
        assertThat(say(GROUP, ALICE, "/edit #" + id + " -50")).contains("1,200 → 1,150");
        assertThat(say(GROUP, ALICE, "/edit " + id + " =800")).contains("1,150 → 800");
        assertThat(say(GROUP, BOB, "/total @alice")).contains("Alice 合計", "❌ 未轉帳：1,050", "✅ 已轉帳：0");

        String history = say(GROUP, ALICE, "/history " + id);
        assertThat(history).contains("Alice　新增 1,000", "Alice　1,000 → 1,200", "Alice　1,200 → 1,150", "Alice　1,150 → 800");

        assertThat(say(GROUP, ALICE, "/del " + id)).contains("已刪除 #" + id);
        assertThat(say(GROUP, BOB, "/total @alice")).contains("❌ 未轉帳：250");
        assertThat(say(GROUP, ALICE, "/edit " + id + " +1")).contains("找不到");
    }

    @Test
    void summaryAcrossMembers() {
        say(GROUP, ALICE, "/add 1000");
        say(GROUP, BOB, "/add 300.5");
        assertThat(say(GROUP, BOB, "/all")).contains("Alice：❌ 1,000｜✅ 0", "Bob：❌ 300.5｜✅ 0", "總計：❌ 1,300.5｜✅ 0");
    }

    @Test
    void markPaidWithCommands() {
        say(GROUP, ALICE, "/add 19000 房租");
        long id = lastEntryId();
        say(GROUP, ALICE, "/add 500 水費");

        assertThat(say(GROUP, BOB, "/paid " + id)).contains("已標記為已轉帳 #" + id, "修改者：Bob", "已轉帳：✅");
        assertThat(say(GROUP, BOB, "/paid " + id)).contains("⚠️", "已經是已轉帳");
        assertThat(say(GROUP, BOB, "/total @alice")).contains("❌ 未轉帳：500", "✅ 已轉帳：19,000");
        assertThat(say(GROUP, BOB, "/all")).contains("Alice：❌ 500｜✅ 19,000");
        // /list 預設只列未轉帳
        assertThat(say(GROUP, BOB, "/list @alice")).contains("水費").doesNotContain("房租");

        assertThat(say(GROUP, BOB, "/unpaid " + id)).contains("已改回未轉帳", "已轉帳：❌");
        assertThat(say(GROUP, ALICE, "/history " + id)).contains("Bob　標記已轉帳 ✅", "Bob　改回未轉帳 ❌");
    }

    @Test
    void rejectsNegativeResultAndBadInput() {
        say(GROUP, ALICE, "/add 100");
        long id = lastEntryId();
        assertThat(say(GROUP, ALICE, "/edit " + id + " -500")).contains("負數").contains("已取消");
        assertThat(say(GROUP, BOB, "/total @alice")).contains("100");
        assertThat(say(GROUP, ALICE, "/add abc")).startsWith("⚠️");
        assertThat(say(GROUP, ALICE, "/add")).contains("請選擇月份"); // 不帶參數 = 引導流程
        assertThat(say(GROUP, ALICE, "/edit " + id)).contains("用法");
        assertThat(say(GROUP, ALICE, "/list @nobody")).contains("找不到 @nobody");
    }

    @Test
    void cannotTouchEntriesOfAnotherGroup() {
        say(GROUP, ALICE, "/add 1000");
        long id = lastEntryId();
        assertThat(say(OTHER_GROUP, BOB, "/edit " + id + " +1")).contains("找不到");
        assertThat(say(OTHER_GROUP, BOB, "/del " + id)).contains("找不到");
        assertThat(say(OTHER_GROUP, BOB, "/history " + id)).contains("找不到");
        assertThat(say(OTHER_GROUP, BOB, "/list @alice")).contains("找不到 @alice");
    }

    @Test
    void ignoresNonCommandsAndUnknownCommands() {
        assertThat(say(GROUP, ALICE, "大家好")).isNull();
        assertThat(say(GROUP, ALICE, "/weather")).isNull();
        assertThat(say(GROUP, ALICE, "/help")).contains("/menu", "/edit");
    }
}
