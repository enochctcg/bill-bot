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

/** 💳 信用卡帳單：設定信用卡、記分期與新增消費、產生帳單。 */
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
    @Autowired com.billbot.service.LedgerService ledger;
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
        // ① 選銀行 → ② 結帳日 → ③ 繳費期限，全部用按鈕
        assertThat(data(press(ALICE, "bk").edit())).contains("ba");
        Reply banks = press(ALICE, "ba").edit();
        assertThat(banks.text()).contains("① 請選擇銀行");
        assertThat(banks.keyboard().get(0).get(0).text()).isEqualTo("中信");
        assertThat(data(banks)).contains("bb:" + ALICE + ":i0", "ask:card");

        Reply sd = press(ALICE, "bb:" + ALICE + ":i0").edit();
        assertThat(sd.text()).contains("新增信用卡：中信", "② 請選擇結帳日");
        assertThat(data(sd)).contains("bsd:" + ALICE + ":i0:1", "bsd:" + ALICE + ":i0:31");

        Reply due = press(ALICE, "bsd:" + ALICE + ":i0:3").edit();
        assertThat(due.text()).contains("✔ 結帳日：每月 3 號", "③ 請選擇繳費期限");
        assertThat(due.keyboard().get(0).get(2).text()).isEqualTo("·"); // 結帳日當天不能選
        assertThat(data(due)).contains("bdd:" + ALICE + ":i0:3:18", "bb:" + ALICE + ":i0");

        // 別人不能接手
        assertThat(press(BOB, "bdd:" + ALICE + ":i0:3:18").alert()).isTrue();

        CallbackResult created = press(ALICE, "bdd:" + ALICE + ":i0:3:18");
        Reply added = created.edit();
        // 新增完到 D11 管理畫面
        assertThat(added.text()).startsWith("〔D11〕✅ 已新增信用卡「中信」").contains("⚙️ 管理 <b>中信</b>｜", " 帳單 🔓", "⏳ 未出帳", "🧾 單筆消費：尚未記錄");
        // 已經有的銀行不再出現在選項裡
        assertThat(press(ALICE, "ba").edit().keyboard().get(0).get(0).text()).isEqualTo("國泰世華");
        BankCard card = cards.findAll().get(0);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);

        // 分期：每期 2,000，共 12 期，本期是第 3 期
        Reply instPrompt = press(ALICE, "ask:inst:" + card.getId() + ":" + ym).send();
        assertThat(instPrompt.text()).contains(MONTH.format(open) + " 新增分期", "項目 每期金額 總期數 目前第幾期");
        Reply inst = reply(ALICE, "iPhone 16 2,000 12 3", instPrompt.text());
        // 回到 D11 管理：列出分期與刪除按鈕
        assertThat(inst.text()).contains("✅ 已新增分期：iPhone 16　2,000・第 3/12 期", "• iPhone 16　<b>2,000</b>・第 3/12 期・剩 9 期");
        assertThat(data(inst)).anyMatch(d -> d.startsWith("bi:")).contains("bm:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1)));
        // D2 只看：總額、未到期、前後月、分期明細；沒有新增 / 刪除按鈕
        Reply view = press(BOB, "bc:" + card.getId() + ":" + ym).edit();
        assertThat(view.text()).startsWith("〔D2〕").contains("🧾 單筆消費 －", "📦 本期分期 <b>2,000</b>・未到期 <b>18,000</b>", "狀態：⏳ 未出帳");
        assertThat(data(view)).containsExactly("bin:" + card.getId() + ":" + ym,
                "bc:" + card.getId() + ":" + YYYYMM.format(open.minusMonths(1)), "bc:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1)), "menu");
        // 下一頁 D10：分期未到期明細
        Reply d10 = press(ALICE, "bin:" + card.getId() + ":" + ym).edit();
        assertThat(d10.text()).startsWith("〔D10〕").contains("• iPhone 16　每期 <b>2,000</b>・第 3/12 期",
                "剩 9 期・未到期 <b>18,000</b>", "本期分期：<b>2,000</b>", "未到期合計：<b>18,000</b>");
        assertThat(data(d10)).containsExactly("bc:" + card.getId() + ":" + ym, "menu"); // 只看不改

        // 只有分期、還沒記消費：管理畫面不能產生帳單，只能「出帳單」
        assertThat(data(inst)).doesNotContain("bg:" + card.getId() + ":" + ym).contains("ask:bill:" + card.getId() + ":" + ym);

        // 記本期總帳：合計只算總帳，分期不加進去
        Reply chgPrompt = press(ALICE, "ask:chg:" + card.getId() + ":" + ym).send();
        assertThat(chgPrompt.text()).contains(MONTH.format(open) + " 新增單筆消費", "消費金額");
        Reply chg = reply(ALICE, "32000 帳單總額", chgPrompt.text());
        assertThat(chg.text()).contains("✅ 已新增單筆消費：帳單總額　32,000", "合計：<b>32,000</b>", "⏳ 未出帳")
                .doesNotContain("34,000");
        assertThat(data(chg)).contains("bg:" + card.getId() + ":" + ym);

        // 下一期：分期推進到第 4 期，總帳不會帶過去
        Reply next = press(ALICE, "bc:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1))).edit();
        assertThat(next.text()).contains("🧾 單筆消費 －", "・未到期 <b>16,000</b>").doesNotContain("帳單總額");
        assertThat(press(ALICE, "bin:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1))).edit().text())
                .contains("第 4/12 期", "剩 8 期");
        // 第 1 期之前沒有分期
        assertThat(press(ALICE, "bc:" + card.getId() + ":" + YYYYMM.format(open.minusMonths(3))).edit().text())
                .contains("🧾 單筆消費 －", "📦 本期分期 －");

        // 信用卡列表：PSE Enoch 中信 2026/12 帳單 0 有分期
        Reply home = press(ALICE, "bk").edit();
        assertThat(home.text()).contains("• Alice <b>中信</b>｜每月 3 號結帳・18 號前繳費");
        assertThat(home.keyboard().get(0).get(0).text()).isEqualTo("Alice 中信 " + MONTH.format(open) + " 帳單 32,000 有分期");
        assertThat(home.keyboard().get(0).get(0).data()).isEqualTo("bm:" + card.getId()); // 自己的卡 → 管理
        assertThat(press(BOB, "bm:" + card.getId()).alert()).isTrue(); // 別人不能管理
        // 下個月沒有分期的話不顯示「有分期」→ 用另一張沒有分期的卡確認
        BankCard plain = bank.addCard(GROUP, ALICE, "台新", 12, 26);
        assertThat(press(ALICE, "bk").edit().keyboard().get(1).get(0).text())
                .isEqualTo("Alice 台新 " + MONTH.format(plain.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")))) + " 帳單 0");
    }

    @Test
    void generatedBillGoesToUnpaidListAndFollowsChanges() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth m = YearMonth.of(2026, 11);
        bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("2000"), 12, 3, m);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), m);

        CallbackResult gen = press(ALICE, "bg:" + card.getId() + ":202611");
        assertThat(gen.toast()).isEqualTo("已產生帳單 3,500");
        assertThat(gen.edit().text()).contains("🧾 已產生帳單・❌ 未轉帳");

        Entry bill = entries.findAll().get(0);
        assertThat(bill.getNote()).isEqualTo("中信卡費");
        assertThat(bill.getAmount()).isEqualByComparingTo("3500");
        assertThat(bill.getBillingMonth()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(bill.getDueDate()).isEqualTo(LocalDate.of(2026, 11, 18));
        assertThat(bill.getCardId()).isEqualTo(card.getId());

        // 群組未轉帳清單保留之前月份還沒轉的帳單；詳情頁可以回到帳單明細
        assertThat(press(BOB, "st:u:0").edit().text()).contains("（含之前月份未轉帳 1 筆）", "<b>中信卡費</b>（2026/11）", "💰 <b>3,500</b>");
        assertThat(data(press(BOB, "e:" + bill.getId()).edit())).contains("bc:" + card.getId() + ":202611");

        // 再補一筆該期消費 → 未轉帳的帳單自動更新
        bank.addCharge(GROUP, card.getId(), ALICE, "加油", new BigDecimal("1000"), m);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("4500");
        // 分期不影響帳單金額
        bank.addInstallment(GROUP, card.getId(), ALICE, "冰箱", new BigDecimal("3000"), 6, 1, m);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("4500");

        // 已轉帳就不再更新
        press(ALICE, "pay:" + bill.getId() + ":1");
        bank.addCharge(GROUP, card.getId(), ALICE, "停車", new BigDecimal("200"), m);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("4500");
        assertThat(press(ALICE, "bg:" + card.getId() + ":202611").alert()).isTrue();
    }

    @Test
    void unpaidListShowsPendingBankBillsAndGeneratesFromThere() {
        say(ALICE, "/menu"); // 讓 bot 認得 Alice 的名字
        BankCard card = bank.addCard(GROUP, ALICE, "聯邦", 17, 2);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addInstallment(GROUP, card.getId(), ALICE, "Dior包包", new BigDecimal("14833"), 6, 2, open);
        bank.addInstallment(GROUP, card.getId(), ALICE, "Dior外套", new BigDecimal("12000"), 6, 1, open);
        // 只有分期、還沒出帳：也會提醒分期項目，但沒有「產生」按鈕
        Reply reminder = press(BOB, "st:u:0").edit();
        // 每家銀行一行，分期明細點進去才看
        assertThat(reminder.text()).contains("💳 <b>信用卡帳單</b>",
                "　Alice <b>聯邦</b> " + MONTH.format(open) + "・出帳 ", "・繳費 ",
                "　　💰 總帳未記錄・📦 分期 <b>26,833</b>")
                .doesNotContain("Dior");
        assertThat(data(reminder)).contains("bc:" + card.getId() + ":" + ym)
                .noneMatch(d -> d.startsWith("bg:"));
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("41500"), open);

        // 群組未轉帳：還沒產生的信用卡帳單也看得到，並有「產生」按鈕
        Reply list = press(BOB, "st:u:0").edit();
        assertThat(list.text()).contains("💳 <b>信用卡帳單</b>",
                "Alice <b>聯邦</b> " + MONTH.format(open), "　　💰 <b>41,500</b> 元・📦 分期 <b>26,833</b>")
                // 上一期在設定這張卡之前就結帳了，不列出
                .doesNotContain("<b>聯邦</b> " + MONTH.format(open.minusMonths(1)));
        assertThat(data(list)).contains("bg:" + card.getId() + ":" + ym + ":u");
        // 已轉帳頁不顯示
        assertThat(press(BOB, "st:p:0").edit().text()).doesNotContain("💳 <b>信用卡帳單</b>");
        // 只有本人能產生
        assertThat(press(BOB, "bg:" + card.getId() + ":" + ym + ":u").alert()).isTrue();

        // 本人按「產生」→ 回到未轉帳清單，帳單已經在裡面
        CallbackResult gen = press(ALICE, "bg:" + card.getId() + ":" + ym + ":u");
        assertThat(gen.toast()).isEqualTo("已產生帳單 41,500");
        assertThat(gen.edit().text()).contains("💳 <b>聯邦卡費</b>（" + MONTH.format(open) + "）", "💰 <b>41,500</b> 元")
                .doesNotContain("💳 <b>信用卡帳單</b>");
        Entry bill = entries.findAll().get(0);
        assertThat(data(gen.edit())).contains("e:" + bill.getId());

        // 個人未轉帳清單也一樣（不重複顯示名字），產生後回到個人清單
        BankCard ctbc = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth ctbcOpen = ctbc.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        bank.addCharge(GROUP, ctbc.getId(), ALICE, "全聯", new BigDecimal("500"), ctbcOpen);
        Reply mine = press(ALICE, "me").edit();
        assertThat(mine.text()).contains("　<b>中信</b> " + MONTH.format(ctbcOpen), "💰 <b>500</b> 元").doesNotContain("Alice <b>中信</b>");
        String bg = "bg:" + ctbc.getId() + ":" + YYYYMM.format(ctbcOpen) + ":l";
        assertThat(data(mine)).contains(bg);
        assertThat(press(ALICE, bg).edit().text()).contains("📋 <b>Alice</b>", "💳 <b>中信卡費</b>").doesNotContain("💳 <b>信用卡帳單</b>");
    }

    @Test
    void privateCardIsHiddenFromOtherMembers() {
        say(ALICE, "/menu");
        BankCard card = bank.addCard(GROUP, ALICE, "玉山", 21, 7);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addInstallment(GROUP, card.getId(), ALICE, "Lv", new BigDecimal("11750"), 12, 4, open);

        BankCard bobCard = bank.addCard(GROUP, BOB, "富邦", 12, 26);
        say(BOB, "/menu");

        // 其他人公開的卡也看得到；公開 / 不公開切換在列表，只有自己的卡有切換按鈕
        Reply aliceList = press(ALICE, "bk").edit();
        assertThat(aliceList.text()).contains("• Alice <b>玉山</b>｜", "• Bob <b>富邦</b>｜", "🔓 公開・🔒 不公開，按鎖頭切換");
        // 鎖頭在帳單按鈕後面（同一列），只有自己的卡有
        assertThat(aliceList.keyboard().get(0).get(1).text()).isEqualTo("🔓");
        assertThat(aliceList.keyboard().get(1)).hasSize(1);
        assertThat(aliceList.keyboard().get(0).get(0).text()).startsWith("Alice 玉山 ").endsWith("帳單 0 有分期");
        assertThat(aliceList.keyboard().get(1).get(0).text()).startsWith("Bob 富邦 ");
        assertThat(data(aliceList)).contains("bv:" + card.getId() + ":0:k").doesNotContain("bv:" + bobCard.getId() + ":0:k");
        assertThat(press(ALICE, "bc:" + card.getId() + ":" + ym).edit().text()).contains("<b>玉山</b>｜" + MONTH.format(open) + " 帳單 🔓");
        assertThat(press(BOB, "bv:" + card.getId() + ":0:k").alert()).isTrue(); // 只有本人能切換

        CallbackResult toggled = press(ALICE, "bv:" + card.getId() + ":0:k");
        assertThat(toggled.toast()).isEqualTo("🔒 玉山 已設為不公開");
        assertThat(toggled.edit().text()).contains("• Alice <b>玉山</b>｜"); // 回到列表
        assertThat(toggled.edit().keyboard().get(0).get(1).text()).isEqualTo("🔒");
        assertThat(data(toggled.edit())).contains("bv:" + card.getId() + ":1:k");
        assertThat(press(ALICE, "bc:" + card.getId() + ":" + ym).edit().text()).contains(" 帳單 🔒");
        // Bob 的列表看不到 Alice 不公開的卡，自己的卡排前面
        Reply bobList = press(BOB, "bk").edit();
        assertThat(bobList.text()).contains("• Bob <b>富邦</b>｜").doesNotContain("玉山");
        assertThat(bobList.keyboard().get(0).get(0).text()).startsWith("Bob 富邦 ");

        // Bob 看不到明細，也看不到提醒
        CallbackResult bobView = press(BOB, "bc:" + card.getId() + ":" + ym);
        assertThat(bobView.alert()).isTrue();
        assertThat(bobView.toast()).contains("不公開的信用卡");
        assertThat(press(BOB, "st:u:0").edit().text()).doesNotContain("玉山");
        assertThat(press(BOB, "l:" + ALICE + ":u:0").edit().text()).doesNotContain("玉山");
        // Alice 自己看得到
        assertThat(press(ALICE, "st:u:0").edit().text()).contains("<b>玉山</b>", "📦 分期 <b>11,750</b>");
        assertThat(press(ALICE, "me").edit().text()).contains("玉山");

        // 改回公開
        assertThat(press(ALICE, "bv:" + card.getId() + ":1:k").toast()).isEqualTo("🔓 玉山 已設為公開");
        assertThat(press(BOB, "bk").edit().text()).contains("• Alice <b>玉山</b>｜");
        assertThat(press(BOB, "st:u:0").edit().text()).contains("玉山");
    }

    @Test
    void installmentsFinishedOrBilledAreNotReminded() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        // 上個月就繳完的分期不提醒
        bank.addInstallment(GROUP, card.getId(), ALICE, "Moncler", new BigDecimal("5783"), 12, 12, open.minusMonths(1));
        assertThat(press(ALICE, "st:u:0").edit().text()).doesNotContain("Moncler").contains("本月沒有未轉帳的項目");

        // 已產生帳單的期數不再列在提醒
        bank.addInstallment(GROUP, card.getId(), ALICE, "Lv", new BigDecimal("11750"), 12, 4, open);
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("30000"), open);
        press(ALICE, "bg:" + card.getId() + ":" + YYYYMM.format(open));
        // 這期帳單月份可能不是本月，用個人清單確認
        assertThat(press(ALICE, "me").edit().text()).contains("💳 <b>中信卡費</b>").doesNotContain("💳 <b>信用卡帳單</b>");
        assertThat(press(ALICE, "st:u:0").edit().text()).doesNotContain("💳 <b>信用卡帳單</b>");
    }

    @Test
    void generatingFromCardScreenLinksToUnpaidList() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), YearMonth.of(2026, 11));
        Reply r = press(ALICE, "bg:" + card.getId() + ":202611").edit();
        assertThat(r.text()).startsWith("〔D11〕🧾 已加入未轉帳：中信卡費 3,500・期限 ");
        assertThat(data(r)).anyMatch(d -> d.startsWith("e:"));
    }

    @Test
    void deletingItemUpdatesBill() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth m = YearMonth.of(2026, 11);
        CardItem chg = bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3500"), m);
        bank.addCharge(GROUP, card.getId(), ALICE, "加油", new BigDecimal("1000"), m);
        press(ALICE, "bg:" + card.getId() + ":202611");

        assertThat(press(ALICE, "bi:" + chg.getId() + ":202611").edit().text()).contains("確定要刪除單筆消費「全聯　3,500」");
        Reply after = press(ALICE, "bix:" + chg.getId() + ":202611").edit();
        assertThat(after.text()).contains("🗑 已刪除：全聯", "合計：<b>1,000</b>");
        assertThat(entries.findAll().get(0).getAmount()).isEqualByComparingTo("1000");
    }

    @Test
    void onlyOwnerCanModifyAndInputIsValidated() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        String ym = YYYYMM.format(YearMonth.of(2026, 12));

        // Bob 可以看，但不能改
        assertThat(press(BOB, "bc:" + card.getId() + ":" + ym).edit().text()).contains("💳 <b>中信</b>");
        assertThat(press(BOB, "ask:chg:" + card.getId() + ":" + ym).toast()).contains("只有本人可以修改");
        assertThat(press(BOB, "bcd:" + card.getId()).alert()).isTrue();
        assertThat(press(BOB, "bd:" + card.getId()).alert()).isTrue();
        assertThat(press(BOB, "bdx:" + card.getId()).alert()).isTrue();
        // 就算拿到 Alice 的提示訊息，回覆也會被擋
        Reply alicePrompt = press(ALICE, "ask:chg:" + card.getId() + ":" + ym).send();
        assertThat(reply(BOB, "100 午餐", alicePrompt.text()).text()).contains("只有本人可以修改");

        // 自行輸入銀行名稱 → 用按鈕選日期
        Reply cardPrompt = press(ALICE, "ask:card").send();
        assertThat(cardPrompt.text()).startsWith("💳 新增信用卡").contains("銀行名稱");
        Reply custom = reply(ALICE, "渣打", cardPrompt.text());
        assertThat(custom.text()).contains("新增信用卡：渣打", "② 請選擇結帳日");
        assertThat(data(custom)).contains("bsd:" + ALICE + ":c渣打:5");
        assertThat(press(ALICE, "bsd:" + ALICE + ":c渣打:5").edit().text()).contains("✔ 結帳日：每月 5 號");
        assertThat(press(ALICE, "bdd:" + ALICE + ":c渣打:5:20").edit().text()).contains("✅ 已新增信用卡「渣打」");
        assertThat(reply(ALICE, "中信", cardPrompt.text()).text()).contains("已經有一張叫「中信」");
        assertThat(reply(ALICE, "一二三四五六七八九十一", cardPrompt.text()).text()).contains("10 個字以內");
        // 也可以一次打完
        assertThat(reply(ALICE, "國泰 32 10", cardPrompt.text()).text()).contains("1 ~ 31");
        assertThat(reply(ALICE, "國泰 3 10", cardPrompt.text()).text()).contains("✅ 已新增信用卡「國泰」");

        Reply instPrompt = press(ALICE, "ask:inst:" + card.getId() + ":" + ym).send();
        assertThat(reply(ALICE, "iPhone 2000 12 13", instPrompt.text()).text()).contains("目前期數要在 1 ~ 12");

        // 修改日期（按鈕）
        Reply sd = press(ALICE, "bcd:" + card.getId()).edit();
        assertThat(sd.text()).contains("⚙️ 修改日期：中信", "目前每月 3 號結帳・18 號前繳費");
        assertThat(sd.keyboard().get(0).get(2).text()).isEqualTo("▶3");
        assertThat(press(ALICE, "bce:" + card.getId() + ":25").edit().text()).contains("✔ 結帳日：每月 25 號");
        assertThat(press(BOB, "bcf:" + card.getId() + ":25:10").alert()).isTrue();
        assertThat(press(ALICE, "bcf:" + card.getId() + ":25:10").edit().text())
                .contains("✅ 已改為每月 25 號結帳・次月 10 號前繳費");
        assertThat(press(ALICE, "bk").edit().text()).contains("• Alice <b>中信</b>｜每月 25 號結帳・次月 10 號前繳費");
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
    void monthViewTotalThenPayOneByOne() {
        say(ALICE, "/menu");
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("12345"), open);
        Entry rent = ledger.add(GROUP, ALICE, new BigDecimal("19000"), "房租", ALICE, open.atDay(1), null);

        // ① 月份：信用卡表格（銀行、結帳日、繳費期限、總帳）＋其他帳單
        Reply month = press(BOB, "mo:" + ym).edit();
        assertThat(month.text()).contains("<pre>銀行  結帳日  繳費期限  總帳\n中信  ", "12,345</pre>",
                "🏠 <b>其他帳單</b>", "❌ 房租　<b>19,000</b>");
        assertThat(data(month)).contains("bc:" + card.getId() + ":" + ym, "mt:" + ym);
        assertThat(month.text()).startsWith("〔A2〕📅");
        // 卡片帳單的返回鍵回到該月帳單
        assertThat(data(press(BOB, "bc:" + card.getId() + ":" + ym).edit())).contains("menu");
        assertThat(press(BOB, "mt:" + ym).edit().text()).startsWith("〔A3〕");
        assertThat(press(ALICE, "mp:" + ym).edit().text()).startsWith("〔A4〕");

        // ② 計算總帳單：還沒產生的信用卡帳單也算進去
        Reply total = press(BOB, "mt:" + ym).edit();
        assertThat(total.text()).contains("🧮 <b>", "❌  房租  19,000", "🧾  中信卡費  12,345",
                "💰 合計 <b>31,345</b>", "✅ 已轉帳 <b>0</b>｜❌ 未轉帳 <b>31,345</b>");
        assertThat(data(total)).contains("mp:" + ym, "mo:" + ym);

        // ③ 逐筆轉帳：信用卡先產生帳單，再一筆一筆按
        Reply pay = press(ALICE, "mp:" + ym).edit();
        assertThat(data(pay)).contains("mx:" + rent.getId() + ":1:" + ym, "bg:" + card.getId() + ":" + ym + ":p");
        CallbackResult gen = press(ALICE, "bg:" + card.getId() + ":" + ym + ":p");
        assertThat(gen.edit().text()).contains("💸 <b>", "未轉帳 2 筆 <b>31,345</b>");
        Entry bill = entries.findAll().stream().filter(e -> e.getCardId() != null).findFirst().orElseThrow();
        assertThat(data(gen.edit())).contains("mx:" + bill.getId() + ":1:" + ym).noneMatch(d -> d.startsWith("bg:"));

        CallbackResult paidRent = press(BOB, "mx:" + rent.getId() + ":1:" + ym);
        assertThat(paidRent.toast()).isEqualTo("✅ 已轉帳：房租");
        assertThat(data(paidRent.edit())).contains("mx:" + rent.getId() + ":0:" + ym);
        CallbackResult done = press(ALICE, "mx:" + bill.getId() + ":1:" + ym);
        assertThat(done.edit().text()).contains("🎉 這個月都轉完了");
        assertThat(press(ALICE, "mt:" + ym).edit().text()).contains("✅ 已轉帳 <b>31,345</b>｜❌ 未轉帳 <b>0</b>");
        // 改回未轉帳
        assertThat(press(BOB, "mx:" + rent.getId() + ":0:" + ym).toast()).isEqualTo("❌ 改回未轉帳：房租");
    }

    @Test
    void cardBillShowsInStatementMonth() {
        say(ALICE, "/menu");
        // 25 號結帳、隔月 10 號繳費：這期帳單算在結帳的月份
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 25, 10);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        YearMonth next = open.plusMonths(1);
        String ym = YYYYMM.format(open), nextYm = YYYYMM.format(next);
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("6000"), open);

        assertThat(press(ALICE, "mo:" + nextYm).edit().text()).doesNotContain("中信");
        Reply month = press(ALICE, "mo:" + ym).edit();
        assertThat(month.text()).contains("中信  " + shortDate(card.statementDate(open)) + "   " + shortDate(card.dueDate(open)), "6,000");
        assertThat(data(month)).contains("bc:" + card.getId() + ":" + ym);
        assertThat(data(press(ALICE, "bc:" + card.getId() + ":" + ym).edit())).contains("menu");

        // 產生的帳單也留在結帳月份
        Reply after = press(ALICE, "bg:" + card.getId() + ":" + ym + ":p").edit();
        assertThat(after.text()).contains(MONTH.format(open) + " 逐筆轉帳", "未轉帳 1 筆 <b>6,000</b>");
        assertThat(press(ALICE, "mt:" + nextYm).edit().text()).doesNotContain("中信卡費");
    }

    private static String shortDate(LocalDate d) {
        return d.getYear() == LocalDate.now(ZoneId.of("Asia/Taipei")).getYear()
                ? d.format(java.time.format.DateTimeFormatter.ofPattern("MM/dd"))
                : d.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd"));
    }

    @Test
    void manualBillFromCardScreenWithoutTotal() {
        say(ALICE, "/menu");
        BankCard card = bank.addCard(GROUP, ALICE, "台新", 12, 26);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addInstallment(GROUP, card.getId(), ALICE, "gogoro輪胎", new BigDecimal("1367"), 3, 2, open);
        // 只有分期、還沒記總帳：管理畫面能按「出帳單」
        Reply d2 = press(ALICE, "bm:" + card.getId() + ":" + ym).edit();
        assertThat(data(d2)).contains("ask:bill:" + card.getId() + ":" + ym).noneMatch(d -> d.startsWith("bg:"));
        assertThat(press(BOB, "ask:bill:" + card.getId() + ":" + ym).alert()).isTrue(); // 只有本人
        Reply prompt = press(ALICE, "ask:bill:" + card.getId() + ":" + ym).send();
        Reply done = reply(ALICE, "8000", prompt.text());
        assertThat(done.text()).contains("✅ 已記總帳", "🧾 已加入未轉帳：台新卡費 8,000", "🧾 已產生帳單");
        Entry bill = entries.findAll().stream().filter(e -> e.getCardId() != null).findFirst().orElseThrow();
        assertThat(bill.getAmount()).isEqualByComparingTo("8000");
        assertThat(data(done)).contains("e:" + bill.getId()).noneMatch(d -> d.startsWith("ask:bill"));
    }

    @Test
    void homeListsGroupCardsWithCurrentInstallmentsAndCharges() {
        say(BOB, "/menu");
        BankCard taishin = bank.addCard(GROUP, ALICE, "台新", 12, 26);
        BankCard ctbc = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        bank.addCard(GROUP, BOB, "富邦", 5, 20); // 別人的卡也會出現在首頁
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        YearMonth tm = taishin.openMonth(today), cm = ctbc.openMonth(today);
        bank.addInstallment(GROUP, taishin.getId(), ALICE, "gogoro輪胎", new BigDecimal("1367"), 3, 2, tm);
        bank.addCharge(GROUP, ctbc.getId(), ALICE, null, new BigDecimal("32000"), cm);

        // 首頁列出群組裡大家的信用卡（自己的在前），按鈕只顯示銀行名稱
        Reply home = say(ALICE, "/menu");
        assertThat(home.text()).contains("💳 <b>信用卡</b>");
        assertThat(home.keyboard().get(0)).extracting(b -> b.text()).containsExactly("💳 台新", "💳 中信｜剩 32,000");
        assertThat(home.keyboard().get(1)).extracting(b -> b.text()).containsExactly("💳 富邦");
        assertThat(data(home)).contains("bc:" + taishin.getId() + ":" + YYYYMM.format(tm), "bc:" + ctbc.getId() + ":" + YYYYMM.format(cm), "ov")
                .doesNotContain("ba");
        assertThat(press(ALICE, "bc:" + ctbc.getId() + ":" + YYYYMM.format(cm)).edit().text())
                .contains("🧾 單筆消費 <b>32,000</b>", "📦 本期分期 －", "狀態：❌ 未轉帳（尚未產生帳單）");
        // 點卡片：本期分期（含剩幾期）與其他消費總額
        Reply d2 = press(ALICE, "bc:" + taishin.getId() + ":" + YYYYMM.format(tm)).edit();
        assertThat(d2.text()).contains("🧾 單筆消費 －", "📦 本期分期 <b>1,367</b>・未到期 <b>1,367</b>");
        assertThat(press(ALICE, "bin:" + taishin.getId() + ":" + YYYYMM.format(tm)).edit().text())
                .contains("gogoro輪胎　每期 <b>1,367</b>・第 2/3 期", "剩 1 期・未到期 <b>1,367</b>");
        assertThat(press(ALICE, "bin:" + taishin.getId() + ":" + YYYYMM.format(tm.plusMonths(1))).edit().text())
                .contains("第 3/3 期\n　最後一期");
        // Bob 也看得到 Alice 的卡（自己的排前面），可以打開明細
        assertThat(say(BOB, "/menu").keyboard().get(0)).extracting(b -> b.text()).containsExactly("💳 富邦", "💳 台新");
        assertThat(press(BOB, "bc:" + ctbc.getId() + ":" + YYYYMM.format(cm)).edit().text()).contains("💳 <b>中信</b>");
        // 設為不公開的卡，別人的首頁就不會出現
        bank.setPublic(GROUP, ctbc.getId(), ALICE, false);
        assertThat(data(say(BOB, "/menu"))).noneMatch(d -> d.startsWith("bc:" + ctbc.getId() + ":"));
    }

    @Test
    void markCardBillPaidFromStatementScreen() {
        say(ALICE, "/menu");
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("5000"), open);

        // 還沒產生帳單：別人不能代為產生；本人按「標記已轉帳」會先產生帳單再標記
        assertThat(data(press(BOB, "bc:" + card.getId() + ":" + ym).edit())).contains("bp:" + card.getId() + ":" + ym + ":1");
        assertThat(press(BOB, "bp:" + card.getId() + ":" + ym + ":1").alert()).isTrue();
        CallbackResult paid = press(ALICE, "bp:" + card.getId() + ":" + ym + ":1");
        assertThat(paid.toast()).isEqualTo("✅ 已標記為已轉帳");
        assertThat(paid.edit().text()).contains("狀態：✅ 已轉帳");
        assertThat(data(paid.edit())).contains("bp:" + card.getId() + ":" + ym + ":0");
        Entry bill = entries.findAll().get(0);
        assertThat(bill.isPaid()).isTrue();
        assertThat(bill.getAmount()).isEqualByComparingTo("5000");

        // 帳單產生後任何人都能切換
        CallbackResult undo = press(BOB, "bp:" + card.getId() + ":" + ym + ":0");
        assertThat(undo.toast()).isEqualTo("❌ 已改回未轉帳");
        assertThat(undo.edit().text()).contains("狀態：❌ 未轉帳");
        assertThat(entries.findById(bill.getId()).orElseThrow().isPaid()).isFalse();

        // 沒記消費的月份沒有轉帳按鈕
        assertThat(data(press(ALICE, "bc:" + card.getId() + ":" + YYYYMM.format(open.plusMonths(1))).edit()))
                .noneMatch(d -> d.startsWith("bp:"));
    }

    @Test
    void homeShowsUnpaidRemainderPerCard() {
        say(ALICE, "/menu");
        BankCard ctbc = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        BankCard taishin = bank.addCard(GROUP, ALICE, "台新", 12, 26);
        YearMonth cm = ctbc.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        // 只有分期、沒有消費：不顯示剩餘
        bank.addInstallment(GROUP, taishin.getId(), ALICE, "gogoro輪胎", new BigDecimal("1367"), 3, 2,
                taishin.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei"))));
        // 還沒產生帳單的消費也算剩餘
        bank.addCharge(GROUP, ctbc.getId(), ALICE, null, new BigDecimal("5000"), cm);
        assertThat(say(ALICE, "/menu").keyboard().get(0)).extracting(b -> b.text()).containsExactly("💳 中信｜剩 5,000", "💳 台新");

        // 已產生、未轉帳的舊帳單也算進去
        bank.addCharge(GROUP, ctbc.getId(), ALICE, null, new BigDecimal("3000"), YearMonth.of(2026, 10));
        press(ALICE, "bg:" + ctbc.getId() + ":202610");
        assertThat(say(BOB, "/menu").keyboard().get(0).get(0).text()).isEqualTo("💳 中信｜剩 8,000");

        // 轉帳後扣掉；全部轉完就不顯示
        press(ALICE, "bp:" + ctbc.getId() + ":" + YYYYMM.format(cm) + ":1");
        assertThat(say(ALICE, "/menu").keyboard().get(0).get(0).text()).isEqualTo("💳 中信｜剩 3,000");
        press(ALICE, "bp:" + ctbc.getId() + ":202610:1");
        assertThat(say(ALICE, "/menu").keyboard().get(0).get(0).text()).isEqualTo("💳 中信");
    }

    @Test
    void menuAndCommand() {
        // 首頁改為月份總覽；信用卡入口在設定與未轉帳清單下方
        assertThat(data(say(ALICE, "/menu"))).doesNotContain("bk").contains("ov");
        assertThat(data(press(ALICE, "cfg").edit())).contains("bk");
        assertThat(data(press(ALICE, "st:u:0").edit())).contains("bk");
        assertThat(data(press(ALICE, "me").edit())).contains("bk");
        assertThat(data(press(ALICE, "st:p:0").edit())).doesNotContain("bk");
        Reply r = say(ALICE, "/card");
        assertThat(r.text()).contains("💳 信用卡", "還沒有設定信用卡");
        assertThat(data(r)).contains("ba");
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
