package com.billbot;

import com.billbot.bot.*;
import com.billbot.bot.Reply.Button;
import com.billbot.domain.EntryChangeRepository;
import com.billbot.domain.EntryRepository;
import com.billbot.domain.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 模擬使用者按按鈕操作。 */
@SpringBootTest
class ButtonFlowTest {

    static final long GROUP = -100L;
    static final long ALICE = 1L;
    static final long BOB = 2L;

    @Autowired CommandHandler commands;
    @Autowired CallbackHandler callbacks;
    @Autowired EntryRepository entries;
    @Autowired EntryChangeRepository changes;
    @Autowired MemberRepository members;

    @BeforeEach
    void clean() {
        changes.deleteAll();
        entries.deleteAll();
        members.deleteAll();
    }

    private static String name(long user) {
        return user == ALICE ? "alice" : "bob";
    }

    private Reply say(long user, String text) {
        return reply(user, text, null);
    }

    /** 回覆 bot 的某則訊息（例如輸入提示）。 */
    private Reply reply(long user, String text, String botText) {
        String n = name(user);
        IncomingMessage msg = new IncomingMessage(GROUP, "supergroup", user, n, n.toUpperCase().charAt(0) + n.substring(1),
                text, botText == null ? null : 999L, botText == null ? null : "BillBot", null, botText != null, botText);
        return commands.handle(msg).orElse(null);
    }

    private CallbackResult press(long user, String data) {
        return press(GROUP, user, data);
    }

    private CallbackResult press(long chat, long user, String data) {
        String n = name(user);
        CallbackResult r = callbacks.handle(new CallbackEvent(chat, 50L, user, n, n.toUpperCase().charAt(0) + n.substring(1), data));
        if (r.edit() != null) assertValidButtons(r.edit());
        if (r.send() != null) assertValidButtons(r.send());
        return r;
    }

    private static List<String> data(Reply r) {
        return r.keyboard().stream().flatMap(List::stream).map(Button::data).toList();
    }

    /** Telegram 限制 callback_data 最多 64 bytes。 */
    private static void assertValidButtons(Reply r) {
        if (r.keyboard() == null) return;
        r.keyboard().stream().flatMap(List::stream).forEach(b ->
                assertThat(b.data().getBytes(StandardCharsets.UTF_8).length).isBetween(1, 64));
    }

    private long lastEntryId() {
        return entries.findAll().stream().mapToLong(e -> e.getId()).max().orElseThrow();
    }

    @Test
    void menuHasButtons() {
        Reply menu = say(ALICE, "/menu");
        java.time.YearMonth now = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Taipei"));
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("yyyyMM");
        assertThat(data(menu)).containsExactly("mo:" + now.minusMonths(1).format(f), "mo:" + now.format(f),
                "mo:" + now.plusMonths(1).format(f), "ask:add", "cfg");
        assertThat(menu.text()).contains("📒 <b>記帳首頁</b>");
        // 設定裡放原本的清單入口
        assertThat(data(press(ALICE, "cfg").edit())).contains("bk", "st:u:0", "st:p:0", "me", "mem:0", "sum", "menu");
        // 月份帳單：本月記一筆後會出現在當月
        reply(ALICE, "500 房租", "➕ 記一筆\n@alice 請「回覆這則訊息」輸入金額與備註，例：1000 午餐");
        Reply month = press(ALICE, "mo:" + now.format(f)).edit();
        assertThat(month.text()).contains("📅 <b>" + now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM")) + " 帳單</b>", "房租", "<b>500</b>");
        assertThat(data(month)).contains("mo:" + now.minusMonths(1).format(f), "mo:" + now.plusMonths(1).format(f), "ask:add", "menu");
        assertThat(say(ALICE, "/start").text()).isEqualTo(say(ALICE, "/menu").text()).contains("<b>500</b>");
    }

    @Test
    void legacyAddPromptStillWorks() {
        // 舊版「➕ 記一筆」打字提示（升級前已送出的訊息）仍可回覆
        Reply added = reply(ALICE, "1,000 午餐", "➕ 記一筆\n@alice 請「回覆這則訊息」輸入金額與備註，例：1000 午餐");
        assertThat(added.text()).contains("已記錄", "提交人：Alice", "項目：午餐", "金額：1,000", "已轉帳：❌");
        assertThat(data(added)).contains("pay:" + lastEntryId() + ":1", "e:" + lastEntryId(), "ask:add", "me");

        // 回覆 bot 的其他訊息不處理
        assertThat(reply(ALICE, "1000", "📊 群組合計")).isNull();
    }

    @Test
    void bobFindsAliceAndAdjustsWithButtons() {
        say(ALICE, "/add 1000 午餐");
        long id = lastEntryId();

        Reply memberList = press(BOB, "mem:0").edit();
        assertThat(memberList.keyboard().get(0).get(0).text()).isEqualTo("Alice　❌ 1,000｜✅ 0");
        assertThat(data(memberList)).contains("l:" + ALICE + ":u:0");

        Reply list = press(BOB, "l:" + ALICE + ":u:0").edit();
        assertThat(list.html()).isTrue();
        assertThat(list.text()).contains("<b>Alice</b>", "❌ 未轉帳｜1 筆｜合計 <b>1,000</b>");
        // 舊格式按鈕（l:{owner}:{page}）仍可用
        assertThat(press(BOB, "l:" + ALICE + ":0").edit().text()).isEqualTo(list.text());
        assertThat(data(list)).contains("e:" + id);

        Reply detail = press(BOB, "e:" + id).edit();
        assertThat(detail.text()).contains("#" + id, "提交人：Alice", "項目：午餐", "金額：1,000", "已轉帳：❌", "變更時間：");
        // 詳情只留：轉帳、編輯、返回、首頁
        assertThat(data(detail)).containsExactly("pay:" + id + ":1", "ed:" + id, "l:" + ALICE + ":u:0", "menu");
        assertThat(detail.keyboard().get(2).get(1).text()).isEqualTo("🏠 首頁");

        // Bob 不能編輯 Alice 的項目
        CallbackResult bobEdit = press(BOB, "ed:" + id);
        assertThat(bobEdit.alert()).isTrue();
        assertThat(bobEdit.toast()).contains("只有本人可以編輯");
        assertThat(press(BOB, "a:" + id + ":+500").alert()).isTrue();
        assertThat(press(BOB, "d:" + id).alert()).isTrue();
        assertThat(press(BOB, "ask:adj:" + id).alert()).isTrue();

        // Alice 按「編輯」才展開編輯按鈕
        Reply editing = press(ALICE, "ed:" + id).edit();
        assertThat(editing.text()).startsWith("✏️ 編輯 #" + id);
        assertThat(data(editing)).contains("a:" + id + ":+100", "a:" + id + ":-1000", "ask:adj:" + id, "ask:set:" + id,
                "h:" + id, "d:" + id, "e:" + id).doesNotContain("pay:" + id + ":1");

        CallbackResult plus = press(ALICE, "a:" + id + ":+500");
        assertThat(plus.toast()).contains("1,000 → 1,500");
        assertThat(plus.edit().text()).startsWith("✏️ 編輯").contains("金額：1,500"); // 留在編輯畫面

        CallbackResult minus = press(ALICE, "a:" + id + ":-1000");
        assertThat(minus.edit().text()).contains("金額：500");

        CallbackResult tooMuch = press(ALICE, "a:" + id + ":-1000");
        assertThat(tooMuch.alert()).isTrue();
        assertThat(tooMuch.toast()).contains("負數");
        assertThat(tooMuch.edit()).isNull();

        assertThat(press(BOB, "h:" + id).edit().text()).contains("Alice　新增 1,000", "Alice　1,000 → 1,500", "Alice　1,500 → 500");
        // 「完成」回到精簡的詳情
        assertThat(data(press(ALICE, "e:" + id).edit())).containsExactly("pay:" + id + ":1", "ed:" + id, "l:" + ALICE + ":u:0", "menu");
    }

    @Test
    void paidAndUnpaidAreSeparated() {
        say(ALICE, "/add 19000 房租");
        long rent = lastEntryId();
        say(BOB, "/add 300 午餐");
        long lunch = lastEntryId();

        // 標記已轉帳
        CallbackResult paid = press(BOB, "pay:" + rent + ":1");
        assertThat(paid.toast()).contains("已轉帳");
        assertThat(paid.edit().text()).contains("已轉帳：✅");
        assertThat(data(paid.edit())).contains("pay:" + rent + ":0", "l:" + ALICE + ":p:0");
        assertThat(press(BOB, "pay:" + rent + ":1").alert()).isTrue(); // 重複標記

        // 選單的未轉帳 / 已轉帳分開列
        Reply unpaidList = press(BOB, "st:u:0").edit();
        assertThat(unpaidList.text()).contains("❌ 未轉帳｜1 筆｜合計 <b>300</b>",
                        "📌 <b>午餐</b>（" + BillBotFlowTest.THIS_MONTH + "）\n　💰 <b>300</b> 元・📅 無期限")
                .doesNotContain("房租");
        assertThat(unpaidList.keyboard().get(0).get(0).text()).isEqualTo("▶ ❌ 未轉帳 (1)");
        assertThat(unpaidList.keyboard().get(0).get(1).text()).isEqualTo("✅ 已轉帳 (1)");

        Reply paidList = press(BOB, "st:p:0").edit();
        assertThat(paidList.text()).contains("✅ 已轉帳｜1 筆｜合計 <b>19,000</b>",
                        "✅ <b>房租</b>（" + BillBotFlowTest.THIS_MONTH + "）\n　💰 <b>19,000</b> 元・📅 無期限")
                .doesNotContain("午餐");
        assertThat(data(paidList)).contains("e:" + rent);

        // 個人清單也分開
        assertThat(press(BOB, "l:" + ALICE + ":u:0").edit().text()).contains("Alice 沒有未轉帳的項目");
        assertThat(press(BOB, "l:" + ALICE + ":p:0").edit().text()).contains("房租");
        assertThat(press(BOB, "sum").edit().text()).contains("Alice：❌ 0｜✅ 19,000", "Bob：❌ 300｜✅ 0");

        // 改回未轉帳
        assertThat(press(BOB, "pay:" + rent + ":0").edit().text()).contains("已轉帳：❌");
        assertThat(press(BOB, "st:p:0").edit().text()).contains("目前沒有已轉帳的項目");
        assertThat(press(BOB, "st:x:0").alert()).isTrue();
    }

    @Test
    void customAdjustAndSetThroughPrompts() {
        say(ALICE, "/add 1000");
        long id = lastEntryId();

        Reply adjPrompt = press(ALICE, "ask:adj:" + id).send();
        assertThat(adjPrompt.text()).contains("#" + id, "目前金額 1,000");
        assertThat(reply(ALICE, "+250", adjPrompt.text()).text()).contains("1,000 → 1,250", "修改者：Alice");
        assertThat(reply(ALICE, "250", adjPrompt.text()).text()).contains("⚠️", "+金額 或 -金額");
        assertThat(reply(ALICE, "-50", adjPrompt.text()).text()).contains("1,250 → 1,200");
        // 別人回覆同一則提示也會被擋
        assertThat(reply(BOB, "+1", adjPrompt.text()).text()).contains("只有本人可以編輯");

        Reply setPrompt = press(ALICE, "ask:set:" + id).send();
        Reply set = reply(ALICE, "1500", setPrompt.text());
        assertThat(set.text()).contains("1,200 → 1,500");
        assertThat(data(set)).contains("a:" + id + ":+100"); // 結果附上同一筆的操作按鈕
    }

    @Test
    void deleteNeedsConfirmation() {
        say(ALICE, "/add 1000");
        long id = lastEntryId();

        Reply confirm = press(ALICE, "d:" + id).edit();
        assertThat(data(confirm)).containsExactly("dc:" + id, "ed:" + id);
        assertThat(entries.findById(id).orElseThrow().isDeleted()).isFalse();

        assertThat(press(BOB, "dc:" + id).alert()).isTrue();
        CallbackResult done = press(ALICE, "dc:" + id);
        assertThat(done.edit().text()).contains("已刪除 #" + id);
        assertThat(entries.findById(id).orElseThrow().isDeleted()).isTrue();

        assertThat(press(BOB, "e:" + id).alert()).isTrue(); // 已刪除的項目按了會提示
        assertThat(press(BOB, "a:" + id + ":+100").alert()).isTrue();
    }

    @Test
    void myItemsAndPaging() {
        for (int i = 1; i <= 10; i++) say(ALICE, "/add " + i);

        Reply page1 = press(ALICE, "me").edit();
        assertThat(page1.text()).contains("10 筆｜合計 <b>55</b>");
        assertThat(data(page1)).filteredOn(d -> d.startsWith("e:")).hasSize(8);
        assertThat(data(page1)).contains("l:" + ALICE + ":u:1", "noop");

        Reply page2 = press(ALICE, "l:" + ALICE + ":u:1").edit();
        assertThat(data(page2)).filteredOn(d -> d.startsWith("e:")).hasSize(2);
        assertThat(data(page2)).contains("l:" + ALICE + ":u:0");

        assertThat(press(BOB, "me").edit().text()).contains("Bob 沒有未轉帳的項目");
        assertThat(press(BOB, "sum").edit().text()).contains("Alice：❌ 55｜✅ 0", "總計：❌ 55｜✅ 0");
    }

    @Test
    void badOrForeignButtonsAreRejected() {
        say(ALICE, "/add 1000");
        long id = lastEntryId();
        assertThat(press(-200L, BOB, "e:" + id).alert()).isTrue();
        assertThat(press(-200L, BOB, "a:" + id + ":+1").alert()).isTrue();
        assertThat(press(BOB, "e:abc").alert()).isTrue();
        assertThat(press(BOB, "whatever").alert()).isTrue();
        CallbackResult noop = press(BOB, "noop");
        assertThat(noop.edit()).isNull();
        assertThat(noop.toast()).isNull();
    }
}
