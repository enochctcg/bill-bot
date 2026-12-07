package com.billbot;

import com.billbot.bot.*;
import com.billbot.bot.Reply.Button;
import com.billbot.domain.*;
import com.billbot.service.LedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 「記一筆」引導流程：月份 → 項目 → 金額 → 繳費期限 → 確認。 */
@SpringBootTest
class WizardFlowTest {

    static final long GROUP = -100L;
    static final long ALICE = 1L;
    static final long BOB = 2L;
    static final ZoneId TZ = ZoneId.of("Asia/Taipei");

    @Autowired CommandHandler commands;
    @Autowired CallbackHandler callbacks;
    @Autowired LedgerService ledger;
    @Autowired EntryRepository entries;
    @Autowired EntryChangeRepository changes;
    @Autowired EntryDraftRepository drafts;
    @Autowired MemberRepository members;

    long draft;

    @BeforeEach
    void clean() {
        changes.deleteAll();
        entries.deleteAll();
        drafts.deleteAll();
        members.deleteAll();
    }

    private static String name(long user) {
        return user == ALICE ? "alice" : "bob";
    }

    private CallbackResult press(long user, String data) {
        String n = name(user);
        CallbackResult r = callbacks.handle(new CallbackEvent(GROUP, 50L, user, n,
                Character.toUpperCase(n.charAt(0)) + n.substring(1), data));
        if (r.edit() != null) assertValidButtons(r.edit());
        if (r.send() != null) assertValidButtons(r.send());
        return r;
    }

    /** 按流程按鈕：w:{draft}:{action}。 */
    private Reply w(String action) {
        CallbackResult r = press(ALICE, "w:" + draft + ":" + action);
        assertThat(r.alert()).as("按 %s 不該失敗：%s", action, r.toast()).isFalse();
        return r.edit();
    }

    private MessageOutcome reply(long user, String text, String botText) {
        String n = name(user);
        return commands.process(new IncomingMessage(GROUP, "supergroup", user, n,
                Character.toUpperCase(n.charAt(0)) + n.substring(1), text, 999L, "BillBot", null, true, botText)).orElseThrow();
    }

    private Reply start() {
        Reply r = press(ALICE, "ask:add").send();
        String any = r.keyboard().get(0).get(0).data(); // w:{id}:y:{year}
        draft = Long.parseLong(any.split(":")[1]);
        return r;
    }

    private static List<String> data(Reply r) {
        return r.keyboard().stream().flatMap(List::stream).map(Button::data).toList();
    }

    private static List<String> labels(Reply r) {
        return r.keyboard().stream().flatMap(List::stream).map(Button::text).toList();
    }

    private static void assertValidButtons(Reply r) {
        if (r.keyboard() == null) return;
        r.keyboard().stream().flatMap(List::stream).forEach(b ->
                assertThat(b.data().getBytes(StandardCharsets.UTF_8).length).as(b.data()).isBetween(1, 64));
    }

    @Test
    void fullFlowWithButtons() {
        int year = YearMonth.now(TZ).getYear();
        Reply month = start();
        assertThat(month.text()).contains("➕ 記一筆（Alice）", "▶ 月份：", "○ 項目：", "① 請選擇月份");
        assertThat(data(month)).contains("w:" + draft + ":m:" + year + "01", "w:" + draft + ":m:" + year + "12", "w:" + draft + ":x");
        assertThat(labels(month)).contains("📍" + YearMonth.now(TZ).getMonthValue() + "月");

        // 換年份
        assertThat(data(w("y:" + (year - 1)))).contains("w:" + draft + ":m:" + (year - 1) + "03");

        Reply item = w("m:" + (year - 1) + "03");
        assertThat(item.text()).contains("✔ 月份：" + (year - 1) + "/03", "▶ 項目：", "② 請選擇項目");
        assertThat(labels(item)).contains("房租", "水費", "電費", "✏️ 自行輸入", "⬅️ 上一步");

        Reply amount = w("i:房租");
        assertThat(amount.text()).contains("✔ 項目：房租", "▶ 金額：0 ▌", "③");
        w("k:1");
        w("k:9");
        assertThat(w("k:000").text()).contains("金額：19,000 ▌");
        assertThat(w("k:bs").text()).contains("金額：1,900 ▌");
        w("k:0");

        Reply due = w("kok");
        assertThat(due.text()).contains("✔ 金額：19,000", "▶ 繳費期限：", "④");
        assertThat(labels(due)).contains("一", "日", "31", "月底（" + (year - 1) + "/03/31）", "不設定期限");
        assertThat(labels(due)).contains((year - 1) + " 年 3 月");
        assertThat(data(w("dm:" + (year - 1) + "04"))).contains("w:" + draft + ":d:" + (year - 1) + "0430");

        Reply confirm = w("d:" + (year - 1) + "0405");
        assertThat(confirm.text()).contains("請確認內容", "提交人：Alice", "月份：" + (year - 1) + "/03",
                "項目：房租", "金額：19,000", "繳費期限：" + (year - 1) + "/04/05");

        // 從確認畫面回去改金額：鍵盤帶入原本的金額，確定後直接回到確認
        assertThat(w("go:AMOUNT").text()).contains("金額：19,000 ▌");
        w("k:bs");
        assertThat(w("kok").text()).contains("請確認內容", "金額：1,900");

        Reply done = w("ok");
        assertThat(done.text()).contains("已記錄 #", "提交人：Alice", "月份：" + (year - 1) + "/03", "項目：房租",
                "金額：1,900", "繳費期限：" + (year - 1) + "/04/05", "已轉帳：❌");

        Entry e = entries.findAll().get(0);
        assertThat(e.getBillingMonth()).isEqualTo(LocalDate.of(year - 1, 3, 1));
        assertThat(e.getDueDate()).isEqualTo(LocalDate.of(year - 1, 4, 5));
        assertThat(e.getAmount()).isEqualByComparingTo("1900");
        assertThat(e.getOwnerId()).isEqualTo(ALICE);
        assertThat(drafts.count()).isZero();

        // 已送出的流程按鈕失效
        assertThat(press(ALICE, "w:" + draft + ":ok").alert()).isTrue();
    }

    @Test
    void typedItemAndAmount() {
        start();
        w("m:" + YearMonth.now(TZ).format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM")));

        Reply itemPrompt = press(ALICE, "w:" + draft + ":it").send();
        assertThat(itemPrompt.forceReply()).isNotNull();
        assertThat(itemPrompt.text()).contains("記一筆 #D" + draft + "「項目」", "@alice");

        // 別人不能替 Alice 回答
        assertThat(reply(BOB, "亂填", itemPrompt.text()).reply().text()).contains("⚠️", "Alice 的記帳流程");

        MessageOutcome afterItem = reply(ALICE, "  管理費  12月 ", itemPrompt.text());
        assertThat(afterItem.reply().text()).contains("✔ 項目：管理費 12月", "▶ 金額");
        // 舊的流程畫面（按鈕所在訊息 50）被收起來
        assertThat(afterItem.edits()).singleElement().satisfies(edit -> {
            assertThat(edit.messageId()).isEqualTo(50L);
            assertThat(edit.reply().text()).contains("已移到下方");
        });

        Reply amountPrompt = press(ALICE, "w:" + draft + ":kt").send();
        assertThat(reply(ALICE, "abc", amountPrompt.text()).reply().text()).startsWith("⚠️");
        assertThat(reply(ALICE, "2,500", amountPrompt.text()).reply().text()).contains("✔ 金額：2,500", "▶ 繳費期限");

        assertThat(w("d:none").text()).contains("繳費期限：不設定");
        assertThat(w("ok").text()).contains("項目：管理費 12月", "金額：2,500", "繳費期限：-");
    }

    @Test
    void suggestsFrequentItemsAndLastAmount() {
        ledger.add(GROUP, BOB, new BigDecimal("19000"), "房租", BOB);
        ledger.add(GROUP, BOB, new BigDecimal("650"), "停車費", BOB);
        ledger.add(GROUP, BOB, new BigDecimal("700"), "停車費", BOB);

        start();
        Reply item = w("m:202601");
        assertThat(labels(item).get(0)).isEqualTo("停車費"); // 最常用的排第一
        assertThat(labels(item)).contains("房租", "水費");

        Reply amount = w("i:停車費");
        assertThat(labels(amount)).contains("上次「停車費」700");
        assertThat(w("ka:700").text()).contains("✔ 金額：700", "▶ 繳費期限");
    }

    @Test
    void backCancelAndGuards() {
        start();
        w("m:202601");
        assertThat(w("back").text()).contains("▶ 月份：2026/01");

        // 金額沒輸入不能確定
        w("m:202601");
        w("i:水費");
        CallbackResult empty = press(ALICE, "w:" + draft + ":kok");
        assertThat(empty.alert()).isTrue();
        assertThat(w("k:0").text()).contains("金額：0 ▌"); // 不允許前導 0

        // 別人按不到
        CallbackResult bob = press(BOB, "w:" + draft + ":k:5");
        assertThat(bob.alert()).isTrue();
        assertThat(bob.toast()).contains("Alice 的記帳流程");

        // 壞掉的按鈕
        assertThat(press(ALICE, "w:" + draft + ":m:abc").alert()).isTrue();
        assertThat(press(ALICE, "w:" + draft + ":go:NOPE").alert()).isTrue();
        assertThat(press(ALICE, "w:99999:m:202601").alert()).isTrue();

        Reply cancelled = w("x");
        assertThat(cancelled.text()).contains("已取消");
        assertThat(drafts.count()).isZero();
        assertThat(entries.count()).isZero();
    }

    private static String shortDate(LocalDate d) {
        return d.getYear() == LocalDate.now(TZ).getYear()
                ? d.format(java.time.format.DateTimeFormatter.ofPattern("MM/dd"))
                : d.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd"));
    }

    @Test
    void listIsSortedByDueDateAndEscaped() {
        LocalDate today = LocalDate.now(TZ);
        Entry noDue = ledger.add(GROUP, ALICE, new BigDecimal("1"), "沒期限", ALICE, today, null);
        Entry later = ledger.add(GROUP, ALICE, new BigDecimal("2"), "<b>晚</b> & 早", ALICE, today, today.plusDays(20));
        Entry sooner = ledger.add(GROUP, ALICE, new BigDecimal("3"), "先到期", ALICE, today, today.plusDays(2));

        Reply list = press(BOB, "st:u:0").edit();
        String t = list.text();
        // 依繳費期限排序，沒期限的最後
        assertThat(t.indexOf("#" + sooner.getId() + " ")).isLessThan(t.indexOf("#" + later.getId() + " "));
        assertThat(t.indexOf("#" + later.getId() + " ")).isLessThan(t.indexOf("#" + noDue.getId() + " "));
        assertThat(list.keyboard().get(1).get(0).data()).isEqualTo("e:" + sooner.getId());
        // 使用者輸入的內容會被跳脫，不會被當成 HTML
        assertThat(t).contains("&lt;b&gt;晚&lt;/b&gt; &amp; 早").doesNotContain("<b><b>");
        // 按鈕文字是純文字，不跳脫
        assertThat(list.keyboard().get(2).get(0).text()).contains("<b>晚</b> & 早");
    }

    @Test
    void overdueIsMarked() {
        LocalDate today = LocalDate.now(TZ);
        Entry late = ledger.add(GROUP, ALICE, new BigDecimal("100"), "電費", ALICE, today.minusMonths(1), today.minusDays(1));
        Entry notYet = ledger.add(GROUP, ALICE, new BigDecimal("200"), "水費", ALICE, today, today.plusDays(1));

        Reply list = press(BOB, "l:" + ALICE + ":u:0").edit();
        assertThat(list.text()).contains("⚠️ #" + late.getId() + " <b>電費</b>", "<b>100</b> 元・<b>已逾期 " + shortDate(today.minusDays(1)) + "</b>");
        assertThat(list.text()).contains("📌 #" + notYet.getId() + " <b>水費</b>", "<b>200</b> 元・期限 " + shortDate(today.plusDays(1)));
        assertThat(list.keyboard().get(1).get(0).text()).startsWith("⚠️ #" + late.getId());
        assertThat(press(BOB, "e:" + late.getId()).edit().text()).contains("逾期");

        // 已轉帳就不算逾期
        assertThat(press(BOB, "pay:" + late.getId() + ":1").edit().text()).doesNotContain("逾期");
        assertThat(press(BOB, "e:" + notYet.getId()).edit().text()).doesNotContain("逾期");
    }
}
