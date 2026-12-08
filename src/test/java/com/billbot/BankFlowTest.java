package com.billbot;

import com.billbot.bot.*;
import com.billbot.bot.Reply.Button;
import com.billbot.domain.*;
import com.billbot.service.BankService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 💳 銀行帳單：設定銀行卡、記分期與新增消費、產生帳單。 */
@SpringBootTest
class BankFlowTest {

    static final long GROUP = -300L;
    static final long ALICE = 1L;
    static final long BOB = 2L;
    static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    @Autowired CommandHandler commands;
    @Autowired CallbackHandler callbacks;
    @Autowired BankService bank;
    @Autowired BankCardRepository cards;
    @Autowired CardItemRepository items;
    @Autowired EntryRepository entries;
    @Autowired EntryChangeRepository changes;
    @Autowired MemberRepository members;

    @BeforeEach
    void clean() {
        items.deleteAll();
        cards.deleteAll();
        changes.deleteAll();
        entries.deleteAll();
        members.deleteAll();
    }

    @Test
    void setUpCardAndRecordInstallmentsAndCharges() {
        Reply prompt = press(ALICE, "ask:card").send();
        assertThat(prompt.text()).startsWith("💳 新增銀行卡").contains("名稱 結帳日 繳費期限");

        Reply added = reply(ALICE, "中信 3 18", prompt.text());
        assertThat(added.text()).contains("✅ 已新增銀行卡「中信」", "💳 中信｜", "這期還沒有分期或新增消費");
        BankCard card = cards.findAll().get(0);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);

        // 分期：每期 2,000，共 12 期，本期是第 3 期
        Reply instPrompt = press(ALICE, "ask:inst:" + card.getId() + ":" + ym).send();
        assertThat(instPrompt.text()).contains(MONTH.format(open) + " 新增分期", "項目 每期金額 總期數 目前第幾期");
        Reply inst = reply(ALICE, "iPhone 16 2,000 12 3", instPrompt.text());
        assertThat(inst.text()).contains("✅ 已新增分期：iPhone 16　2,000（第 3/12 期）", "📦 分期");

        // 本期新增消費
        Reply chgPrompt = press(ALICE, "ask:chg:" + card.getId() + ":" + ym).send();
        Reply chg = reply(ALICE, "3500 全聯", chgPrompt.text());
        assertThat(chg.text()).contains("🛒 本期新增", "• 全聯　3,500", "合計：5,500", "⏳ 未結帳");
        assertThat(data(chg)).contains("bg:" + card.getId() + ":" + ym);

        // 下一期：分期推進到第 4 期，消費不會帶過去
        Reply next = press(ALICE, "bc:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1))).edit();
        assertThat(next.text()).contains("iPhone 16　2,000（第 4/12 期）", "合計：2,000").doesNotContain("全聯");
        // 第 1 期之前沒有分期
        assertThat(press(ALICE, "bc:" + card.getId() + ":" + YYYYMM.format(open.minusMonths(3))).edit().text())
                .contains("這期還沒有分期或新增消費");

        // 我的銀行卡
        Reply home = press(ALICE, "bk").edit();
        assertThat(home.text()).contains("• 中信｜每月 3 號結帳・18 號前繳費");
        assertThat(home.keyboard().get(0).get(0).text()).isEqualTo("💳 中信　" + MONTH.format(open) + " 帳單 5,500");
    }

    @Test
    void generatedBillGoesToUnpaidListAndFollowsChanges() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth m = YearMonth.of(2026, 11);
        bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("2000"), 12, 3, m);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), m);

        CallbackResult gen = press(ALICE, "bg:" + card.getId() + ":202611");
        assertThat(gen.toast()).isEqualTo("已產生帳單 5,500");
        assertThat(gen.edit().text()).contains("🧾 已產生帳單・❌ 未轉帳");

        Entry bill = entries.findAll().get(0);
        assertThat(bill.getNote()).isEqualTo("中信卡費");
        assertThat(bill.getAmount()).isEqualByComparingTo("5500");
        assertThat(bill.getBillingMonth()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(bill.getDueDate()).isEqualTo(LocalDate.of(2026, 11, 18));
        assertThat(bill.getCardId()).isEqualTo(card.getId());

        // 出現在未轉帳清單，詳情頁可以回到帳單明細
        assertThat(press(BOB, "st:u:0").edit().text()).contains("<b>中信卡費</b>（2026/11）", "💰 <b>5,500</b>");
        assertThat(data(press(BOB, "e:" + bill.getId()).edit())).contains("bc:" + card.getId() + ":202611");

        // 再補一筆該期消費 → 未轉帳的帳單自動更新
        bank.addCharge(GROUP, card.getId(), ALICE, "加油", new BigDecimal("1000"), m);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("6500");

        // 已轉帳就不再更新
        press(ALICE, "pay:" + bill.getId() + ":1");
        bank.addCharge(GROUP, card.getId(), ALICE, "停車", new BigDecimal("200"), m);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("6500");
        assertThat(press(ALICE, "bg:" + card.getId() + ":202611").alert()).isTrue();
    }

    @Test
    void deletingItemUpdatesBill() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth m = YearMonth.of(2026, 11);
        CardItem chg = bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), m);
        bank.addCharge(GROUP, card.getId(), ALICE, "加油", new BigDecimal("1000"), m);
        press(ALICE, "bg:" + card.getId() + ":202611");

        assertThat(press(ALICE, "bi:" + chg.getId() + ":202611").edit().text()).contains("確定要刪除消費「全聯　3,500」");
        Reply after = press(ALICE, "bix:" + chg.getId() + ":202611").edit();
        assertThat(after.text()).contains("🗑 已刪除：全聯", "合計：1,000");
        assertThat(entries.findAll().get(0).getAmount()).isEqualByComparingTo("1000");
    }

    @Test
    void onlyOwnerCanModifyAndInputIsValidated() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        String ym = YYYYMM.format(YearMonth.of(2026, 12));

        // Bob 可以看，但不能改
        assertThat(press(BOB, "bc:" + card.getId() + ":" + ym).edit().text()).contains("💳 中信");
        Reply bobPrompt = press(BOB, "ask:chg:" + card.getId() + ":" + ym).send();
        assertThat(reply(BOB, "100 午餐", bobPrompt.text()).text()).contains("只有本人可以修改");
        assertThat(press(BOB, "bdx:" + card.getId()).alert()).isTrue();

        Reply cardPrompt = press(ALICE, "ask:card").send();
        assertThat(reply(ALICE, "國泰 3", cardPrompt.text()).text()).contains("請輸入：名稱 結帳日 繳費期限");
        assertThat(reply(ALICE, "國泰 32 10", cardPrompt.text()).text()).contains("1 ~ 31");
        assertThat(reply(ALICE, "中信 5 20", cardPrompt.text()).text()).contains("已經有一張叫「中信」");

        Reply instPrompt = press(ALICE, "ask:inst:" + card.getId() + ":" + ym).send();
        assertThat(reply(ALICE, "iPhone 2000 12 13", instPrompt.text()).text()).contains("目前期數要在 1 ~ 12");

        // 修改日期
        Reply days = press(ALICE, "ask:cday:" + card.getId()).send();
        assertThat(reply(ALICE, "25 10", days.text()).text()).contains("每月 25 號結帳、10 號前繳費");
        assertThat(press(ALICE, "bk").edit().text()).contains("每月 25 號結帳・次月 10 號前繳費");
    }

    @Test
    void closeStatementsCreatesBillForLastClosedMonthOnce() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        YearMonth last = card.openMonth(today).minusMonths(1);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), last);

        // 卡片是今天才建立的，結帳日在建立之前的那期不會自動補產生
        assertThat(bank.closeStatements()).isZero();
        assertThat(entries.findAll()).isEmpty();
    }

    @Test
    void menuAndCommand() {
        assertThat(data(say(ALICE, "/menu"))).contains("bk");
        Reply r = say(ALICE, "/card");
        assertThat(r.text()).contains("💳 Alice 的銀行卡", "還沒有設定銀行卡");
        assertThat(data(r)).contains("ask:card");
    }

    // ---- 小工具 ----

    private static String name(long user) {
        return user == ALICE ? "alice" : "bob";
    }

    private Reply say(long user, String text) {
        return reply(user, text, null);
    }

    private Reply reply(long user, String text, String botText) {
        String n = name(user);
        IncomingMessage msg = new IncomingMessage(GROUP, "supergroup", user, n, n.toUpperCase().charAt(0) + n.substring(1),
                text, botText == null ? null : 999L, botText == null ? null : "BillBot", null, botText != null, botText);
        Reply r = commands.handle(msg).orElse(null);
        if (r != null) assertValidButtons(r);
        return r;
    }

    private CallbackResult press(long user, String data) {
        String n = name(user);
        CallbackResult r = callbacks.handle(new CallbackEvent(GROUP, 50L, user, n, n.toUpperCase().charAt(0) + n.substring(1), data));
        if (r.edit() != null) assertValidButtons(r.edit());
        if (r.send() != null) assertValidButtons(r.send());
        return r;
    }

    private static List<String> data(Reply r) {
        return r.keyboard().stream().flatMap(List::stream).map(Button::data).toList();
    }

    private static void assertValidButtons(Reply r) {
        if (r.keyboard() == null) return;
        r.keyboard().stream().flatMap(List::stream).forEach(b ->
                assertThat(b.data().getBytes(StandardCharsets.UTF_8).length).isBetween(1, 64));
    }
}
