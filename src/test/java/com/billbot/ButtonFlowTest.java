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
    @Autowired com.billbot.service.LedgerService ledger;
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
        // 還沒有信用卡：首頁只有新增信用卡與總覽
        assertThat(data(menu)).containsExactly("ba", "ov");
        assertThat(menu.text()).startsWith("〔A1〕📒 <b>記帳首頁</b>").contains("群組裡還沒有信用卡");
        // 設定裡放原本的清單入口
        assertThat(data(press(ALICE, "cfg").edit())).contains("bk", "mo:" + now.format(f), "st:u:0", "st:p:0", "me", "mem:0", "menu").doesNotContain("sum");
        // 月份帳單：本月記一筆後會出現在當月
        reply(ALICE, "500 房租", "➕ 記一筆\n@alice 請「回覆這則訊息」輸入金額與備註，例：1000 午餐");
        Reply month = press(ALICE, "mo:" + now.format(f)).edit();
        assertThat(month.text()).contains("📅 <b>" + now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM")) + " 帳單</b>", "房租", "<b>500</b>");
        assertThat(data(month)).contains("mo:" + now.minusMonths(1).format(f), "mo:" + now.plusMonths(1).format(f), "ask:add", "menu");
        assertThat(say(ALICE, "/start").text()).isEqualTo(say(ALICE, "/menu").text());

        // 📊 總覽（整合群組合計）：每個人的未轉帳 / 已轉帳與總計，大家看到的一樣
        Reply ov = press(ALICE, "ov").edit();
        assertThat(ov.text()).startsWith("〔A5〕📊 <b>總覽</b>").contains("Alice：❌ <b>500</b>｜✅ <b>0</b>", "總計：❌ <b>500</b>｜✅ <b>0</b>");
        String thisYm = now.format(f), prevYm = now.minusMonths(1).format(f);
        java.time.format.DateTimeFormatter slash = java.time.format.DateTimeFormatter.ofPattern("yyyy/MM");
        assertThat(data(ov)).containsExactly("st:u:0", "st:p:0", "sm:" + prevYm + ":u:0", "sm:" + prevYm + ":p:0",
                "me", "mem:0", "ask:add", "cfg", "menu");
        assertThat(ov.keyboard().get(0)).extracting(b -> b.text()).containsExactly("❌ 未轉帳 (1)", "✅ 本月已轉 (0)");
        assertThat(ov.keyboard().get(1)).extracting(b -> b.text()).containsExactly("❌ 上月未轉 (0)", "✅ 上月已轉 (0)");
        assertThat(ov.text()).contains("📅 本月 " + now.format(slash) + "：❌ 1 筆 <b>500</b>｜✅ 0 筆 <b>0</b>",
                "📅 上月 " + now.minusMonths(1).format(slash) + "：❌ 0 筆 <b>0</b>｜✅ 0 筆 <b>0</b>");
        press(ALICE, "pay:" + lastEntryId() + ":1");
        assertThat(press(BOB, "ov").edit().text()).contains("Alice：❌ <b>0</b>｜✅ <b>500</b>", "📅 本月 " + now.format(slash) + "：❌ 0 筆 <b>0</b>｜✅ 1 筆 <b>500</b>");

        // 上月未轉 / 上月已轉：只列上個月的項目
        long prevUnpaid = ledger.add(GROUP, ALICE, new java.math.BigDecimal("25000"), "房貸", ALICE, now.minusMonths(1).atDay(1), null).getId();
        long prevPaid = ledger.add(GROUP, BOB, new java.math.BigDecimal("1200"), "電費", BOB, now.minusMonths(1).atDay(1), null).getId();
        ledger.setPaid(GROUP, prevPaid, true, BOB);
        Reply ov2 = press(ALICE, "ov").edit();
        assertThat(ov2.text()).contains("📅 上月 " + now.minusMonths(1).format(slash) + "：❌ 1 筆 <b>25,000</b>｜✅ 1 筆 <b>1,200</b>");
        assertThat(ov2.keyboard().get(1)).extracting(b -> b.text()).containsExactly("❌ 上月未轉 (1)", "✅ 上月已轉 (1)");
        Reply prevU = press(ALICE, "sm:" + prevYm + ":u:0").edit();
        assertThat(prevU.text()).startsWith("〔E2〕📅 <b>" + now.minusMonths(1).format(slash) + "</b>").contains("房貸").doesNotContain("電費", "午餐");
        assertThat(data(prevU)).contains("e:" + prevUnpaid, "sm:" + prevYm + ":p:0", "ov");
        assertThat(press(ALICE, "sm:" + prevYm + ":p:0").edit().text()).contains("電費").doesNotContain("房貸");
        assertThat(press(ALICE, "sm:" + thisYm + ":u:0").edit().text()).contains("這個月沒有未轉帳的項目");
        // 舊的「群組合計」按鈕也到總覽
        assertThat(press(BOB, "sum").edit().text()).startsWith("〔A5〕📊 <b>總覽</b>");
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
        assertThat(detail.text()).contains("#" + id, "提交人：Alice", "項目：午餐", "金額：1,000", "已轉帳：❌", "變更者：Alice", "變更時間：");
        // 詳情只留：轉帳、編輯、返回、首頁
        assertThat(data(detail)).containsExactly("pay:" + id + ":1", "ed:" + id, "l:" + ALICE + ":u:0", "menu");
        assertThat(detail.keyboard().get(2).get(1).text()).isEqualTo("🏠 首頁");

        // Bob 也能編輯 Alice 的項目：提交人還是 Alice，變更者變成 Bob
        assertThat(press(BOB, "ed:" + id).alert()).isFalse();
        CallbackResult bobPlus = press(BOB, "a:" + id + ":+100");
        assertThat(bobPlus.alert()).isFalse();
        assertThat(bobPlus.edit().text()).contains("提交人：Alice", "金額：1,100", "變更者：Bob");
        assertThat(press(BOB, "a:" + id + ":-100").edit().text()).contains("金額：1,000");

        // Alice 按「編輯」才展開編輯按鈕
        Reply editing = press(ALICE, "ed:" + id).edit();
        assertThat(editing.text()).startsWith("〔C2〕✏️ 編輯 #" + id);
        assertThat(data(editing)).contains("a:" + id + ":+100", "a:" + id + ":-1000", "ask:adj:" + id, "ask:set:" + id,
                "h:" + id, "d:" + id, "e:" + id).doesNotContain("pay:" + id + ":1");

        CallbackResult plus = press(ALICE, "a:" + id + ":+500");
        assertThat(plus.toast()).contains("1,000 → 1,500");
        assertThat(plus.edit().text()).startsWith("〔C2〕✏️ 編輯").contains("金額：1,500"); // 留在編輯畫面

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
        assertThat(press(BOB, "sum").edit().text()).contains("Alice：❌ <b>0</b>｜✅ <b>19,000</b>", "Bob：❌ <b>300</b>｜✅ <b>0</b>");

        // 改回未轉帳
        assertThat(press(BOB, "pay:" + rent + ":0").edit().text()).contains("已轉帳：❌");
        assertThat(press(BOB, "st:p:0").edit().text()).contains("📅 " + BillBotFlowTest.THIS_MONTH, "本月沒有已轉帳的項目");
        assertThat(press(BOB, "st:x:0").alert()).isTrue();

        // 群組清單列本月；未轉帳保留之前月份還沒轉的，已轉帳只列本月，下個月的都不列
        java.time.YearMonth now = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Taipei"));
        long lastMonth = ledger.add(GROUP, ALICE, new java.math.BigDecimal("25000"), "房貸", ALICE, now.minusMonths(1).atDay(1), null).getId();
        long nextMonth = ledger.add(GROUP, ALICE, new java.math.BigDecimal("800"), "電費", ALICE, now.plusMonths(1).atDay(1), null).getId();
        Reply group = press(BOB, "st:u:0").edit();
        assertThat(group.text()).startsWith("〔E2〕📅 <b>" + BillBotFlowTest.THIS_MONTH + "</b>（含之前月份未轉帳 1 筆）")
                .contains("房租", "房貸").doesNotContain("電費");
        assertThat(data(group)).contains("e:" + lastMonth).doesNotContain("e:" + nextMonth);
        press(BOB, "pay:" + lastMonth + ":1");
        assertThat(press(BOB, "st:p:0").edit().text()).doesNotContain("房貸"); // 上個月已轉帳的不列
        assertThat(press(BOB, "st:u:0").edit().text()).doesNotContain("房貸", "含之前月份");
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
        // 別人回覆同一則提示也可以改，修改者記成 Bob
        assertThat(reply(BOB, "+1", adjPrompt.text()).text()).contains("1,200 → 1,201", "修改者：Bob", "變更者：Bob");
        assertThat(reply(BOB, "-1", adjPrompt.text()).text()).contains("1,201 → 1,200");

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

        // 別人也能刪
        CallbackResult done = press(BOB, "dc:" + id);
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
        assertThat(press(BOB, "sum").edit().text()).contains("Alice：❌ <b>55</b>｜✅ <b>0</b>", "總計：❌ <b>55</b>｜✅ <b>0</b>");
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
