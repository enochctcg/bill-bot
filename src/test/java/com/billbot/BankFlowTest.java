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

/** 💳 信用卡：設定、分期、當月消費、出帳與轉帳；群組共用一份資料。 */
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
    void setUpCardFromSettings() {
        Reply cfg = press(ALICE, "cfg").edit();
        assertThat(cfg.text()).startsWith("〔D1〕⚙️ <b>設定</b>｜信用卡").contains("還沒有設定信用卡");
        assertThat(data(cfg)).containsExactly("ba", "menu");

        // ① 選銀行 → ② 結帳日 → ③ 繳費期限，全部用按鈕
        Reply banks = press(ALICE, "ba").edit();
        assertThat(banks.text()).contains("① 請選擇銀行");
        assertThat(banks.keyboard().get(0).get(0).text()).isEqualTo("中信");
        assertThat(data(banks)).contains("bb:" + ALICE + ":i0", "ask:card");
        Reply sd = press(ALICE, "bb:" + ALICE + ":i0").edit();
        assertThat(sd.text()).contains("新增信用卡：中信", "② 請選擇結帳日");
        Reply due = press(ALICE, "bsd:" + ALICE + ":i0:3").edit();
        assertThat(due.text()).contains("✔ 結帳日：每月 3 號", "③ 請選擇繳費期限");
        assertThat(due.keyboard().get(0).get(2).text()).isEqualTo("·"); // 結帳日當天不能選
        assertThat(press(BOB, "bdd:" + ALICE + ":i0:3:18").alert()).isTrue(); // 別人不能接手流程

        Reply added = press(ALICE, "bdd:" + ALICE + ":i0:3:18").edit();
        BankCard card = cards.findAll().get(0);
        assertThat(added.text()).startsWith("〔D1〕✅ 已新增信用卡「中信」：每月 3 號結帳・18 號前繳費")
                .contains("• <b>中信</b>｜每月 3 號結帳・18 號前繳費");
        assertThat(data(added)).containsExactly("bs:" + card.getId(), "ba", "menu");

        // 群組共用：Bob 也不能再新增一張「中信」
        assertThat(press(BOB, "ba").edit().keyboard().get(0).get(0).text()).isEqualTo("國泰世華");
        Reply prompt = press(BOB, "ask:card").send();
        assertThat(reply(BOB, "中信", prompt.text()).text()).contains("群組裡已經有一張叫「中信」的信用卡了");
        // 一次打完：名稱 結帳日 繳費期限
        assertThat(reply(BOB, "渣打 12 26", prompt.text()).text()).contains("✅ 已新增信用卡「渣打」：每月 12 號結帳・26 號前繳費");

        // D11：大家都能修改日期、刪除
        Reply d11 = press(BOB, "bs:" + card.getId()).edit();
        assertThat(d11.text()).startsWith("〔D11〕⚙️ <b>中信</b>").contains("每月 3 號結帳・18 號前繳費", "新增者：Alice");
        assertThat(data(d11)).containsExactly("bcd:" + card.getId(), "bd:" + card.getId(), "bk", "menu");
        assertThat(data(press(BOB, "bcd:" + card.getId()).edit())).contains("bce:" + card.getId() + ":5", "bs:" + card.getId());
        assertThat(press(BOB, "bcf:" + card.getId() + ":5:20").edit().text()).contains("✅ 已改為每月 5 號結帳・20 號前繳費");
        assertThat(data(press(BOB, "bd:" + card.getId()).edit())).containsExactly("bdx:" + card.getId(), "bs:" + card.getId());
        assertThat(press(BOB, "bdx:" + card.getId()).edit().text()).startsWith("〔D1〕🗑 已刪除信用卡「中信」").doesNotContain("<b>中信</b>");
    }

    @Test
    void cardScreenShowsInstallmentsChargesAndAmountDue() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String id = card.getId() + ":", ym = YYYYMM.format(open);

        Reply empty = press(BOB, "bc:" + id + ym).edit();
        assertThat(empty.text()).startsWith("〔D2〕💳 <b>中信</b>｜" + MONTH.format(open) + " 帳單")
                .contains("📦 <b>分期</b>：無", "🧾 <b>當月新增</b>：無", "💰 應繳 <b>0</b>", "帳單：📭 這期沒有分期或消費");
        assertThat(data(empty)).containsExactly("bin:" + id + ym, "bch:" + id + ym,
                "bc:" + id + YYYYMM.format(open.minusMonths(1)), "bc:" + id + YYYYMM.format(open.plusMonths(1)), "menu");

        // 調整分期（D10）：Bob 也能新增 Alice 卡片的分期
        Reply d10 = press(BOB, "bin:" + id + ym).edit();
        assertThat(d10.text()).startsWith("〔D10〕📦 <b>中信</b>｜" + MONTH.format(open) + " 調整分期").contains("這期沒有分期");
        assertThat(data(d10)).containsExactly("ask:inst:" + id + ym, "bc:" + id + ym, "menu");
        Reply instPrompt = press(BOB, "ask:inst:" + id + ym).send();
        assertThat(instPrompt.text()).contains(MONTH.format(open) + " 新增分期", "項目 每期金額 總期數 目前第幾期");
        Reply inst = reply(BOB, "iPhone 16 2,000 12 3", instPrompt.text());
        long instId = items.findAll().get(0).getId();
        assertThat(inst.text()).startsWith("〔D10〕✅ 已新增分期：iPhone 16　2,000・第 3/12 期")
                .contains("• iPhone 16　<b>2,000</b>・第 3/12 期・剩 9 期・到 " + MONTH.format(open.plusMonths(9)),
                        "本期分期 <b>2,000</b>・未到期 <b>18,000</b>");
        assertThat(data(inst)).contains("ask:ei:" + instId + ":" + ym, "bi:" + instId + ":" + ym, "ask:inst:" + id + ym);

        // 新增當月消費（D12）
        Reply d12 = press(BOB, "bch:" + id + ym).edit();
        assertThat(d12.text()).startsWith("〔D12〕🧾 <b>中信</b>｜" + MONTH.format(open) + " 當月消費").contains("這期還沒有消費");
        Reply chgPrompt = press(BOB, "ask:chg:" + id + ym).send();
        assertThat(chgPrompt.text()).contains(MONTH.format(open) + " 新增當月消費", "消費金額");
        assertThat(reply(BOB, "1200 全聯", chgPrompt.text()).text())
                .startsWith("〔D12〕✅ 已新增當月消費：全聯　1,200").contains("• 全聯　<b>1,200</b>", "合計 <b>1,200</b>");

        // D2：剩餘分期明細、當月新增、應繳 = 分期 + 當月
        Reply d2 = press(ALICE, "bc:" + id + ym).edit();
        assertThat(d2.text()).contains("📦 <b>分期</b>　本期 <b>2,000</b>・未到期 <b>18,000</b>",
                "• iPhone 16　<b>2,000</b>・第 3/12 期・剩 9 期", "🧾 <b>當月新增</b>　<b>1,200</b>", "• 全聯　<b>1,200</b>",
                "💰 應繳 <b>3,200</b>", "帳單：⏳ 未出帳", "繳費：❌ 未轉帳");
        assertThat(d2.keyboard().get(0)).extracting(Button::text).containsExactly("📦 調整分期（1）", "🧾 新增當月（1）");
        assertThat(d2.keyboard().get(1)).extracting(Button::text).containsExactly("🧾 標記已出帳", "✅ 標記已轉帳");
        assertThat(d2.keyboard().get(1)).extracting(Button::data).containsExactly("bo:" + id + ym + ":1", "bp:" + id + ym + ":1");

        // 下一期：分期推進到第 4 期，當月消費不會帶過去
        assertThat(press(ALICE, "bc:" + id + YYYYMM.format(open.plusMonths(1))).edit().text())
                .contains("第 4/12 期・剩 8 期", "🧾 <b>當月新增</b>：無", "💰 應繳 <b>2,000</b>").doesNotContain("全聯");
        // 第 1 期之前沒有分期
        assertThat(press(ALICE, "bc:" + id + YYYYMM.format(open.minusMonths(3))).edit().text()).contains("📦 <b>分期</b>：無");
    }

    @Test
    void editAndDeleteInstallmentsAndCharges() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String id = card.getId() + ":", ym = YYYYMM.format(open);
        CardItem inst = bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("2000"), 12, 3, open);
        CardItem chg = bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("1200"), open);

        // 修改分期：預設帶目前內容
        Reply ip = press(BOB, "ask:ei:" + inst.getId() + ":" + ym).send();
        assertThat(ip.text()).contains("修改分期", "目前：iPhone 2000 12 3");
        assertThat(reply(BOB, "iPhone 2500 10 4", ip.text()).text())
                .startsWith("〔D10〕✏️ 已修改分期：iPhone　2,500・第 4/10 期").contains("・剩 6 期");
        assertThat(reply(BOB, "iPhone 2000 1 1", ip.text()).text()).contains("總期數要在 2 ~ 120 之間");

        // 修改消費
        Reply cp = press(BOB, "ask:ei:" + chg.getId() + ":" + ym).send();
        assertThat(cp.text()).contains("修改消費", "目前：1200 全聯");
        assertThat(reply(BOB, "1500 家樂福", cp.text()).text()).startsWith("〔D12〕✏️ 已修改消費：家樂福　1,500");
        assertThat(press(ALICE, "bc:" + id + ym).edit().text()).contains("💰 應繳 <b>4,000</b>");

        // 刪除：確認後回到同一個清單
        Reply confirm = press(BOB, "bi:" + chg.getId() + ":" + ym).edit();
        assertThat(confirm.text()).startsWith("〔D9〕確定要刪除消費「家樂福　1,500」");
        assertThat(data(confirm)).containsExactly("bix:" + chg.getId() + ":" + ym, "bch:" + id + ym);
        assertThat(press(BOB, "bix:" + chg.getId() + ":" + ym).edit().text())
                .startsWith("〔D12〕🗑 已刪除：家樂福　1,500").contains("這期還沒有消費");
        assertThat(data(press(BOB, "bi:" + inst.getId() + ":" + ym).edit())).contains("bin:" + id + ym);
        assertThat(press(BOB, "bix:" + inst.getId() + ":" + ym).edit().text()).startsWith("〔D10〕🗑 已刪除：iPhone").contains("這期沒有分期");
    }

    @Test
    void billAndPayToggles() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String id = card.getId() + ":", ym = YYYYMM.format(open);
        assertThat(press(BOB, "bo:" + id + ym + ":1").toast()).contains("這期沒有分期或消費"); // 空的不能出帳

        bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("2000"), 12, 3, open);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("1200"), open);

        // 出帳：應繳合成一筆卡費，放進未轉帳
        CallbackResult billed = press(BOB, "bo:" + id + ym + ":1");
        assertThat(billed.toast()).isEqualTo("已出帳 3,200");
        assertThat(billed.edit().text()).contains("帳單：🧾 已出帳", "繳費：❌ 未轉帳");
        assertThat(billed.edit().keyboard().get(1)).extracting(Button::data).containsExactly("bo:" + id + ym + ":0", "bp:" + id + ym + ":1");
        Entry bill = entries.findAll().get(0);
        assertThat(bill.getNote()).isEqualTo("中信卡費");
        assertThat(bill.getAmount()).isEqualByComparingTo("3200");
        assertThat(bill.getBillingMonth()).isEqualTo(open.atDay(1));
        assertThat(bill.getDueDate()).isEqualTo(card.dueDate(open));
        assertThat(bill.getCardId()).isEqualTo(card.getId());

        // 出帳後再加消費，未轉帳的帳單跟著更新
        bank.addCharge(GROUP, card.getId(), BOB, null, new BigDecimal("800"), open);
        assertThat(entries.findById(bill.getId()).orElseThrow().getAmount()).isEqualByComparingTo("4000");

        // 轉帳
        Reply paid = press(BOB, "bp:" + id + ym + ":1").edit();
        assertThat(paid.text()).contains("繳費：✅ 已轉帳");
        assertThat(paid.keyboard().get(1)).extracting(Button::text).containsExactly("↩️ 改回未出帳", "↩️ 改回未轉帳");
        assertThat(press(BOB, "bo:" + id + ym + ":0").toast()).contains("要先改回未轉帳");
        // 已轉帳後再改內容，帳單金額不變，畫面標示差異
        bank.addCharge(GROUP, card.getId(), BOB, null, new BigDecimal("100"), open);
        assertThat(press(BOB, "bc:" + id + ym).edit().text()).contains("💰 應繳 <b>4,100</b>（帳單 <b>4,000</b>）");

        // 改回未轉帳 → 取消出帳
        assertThat(press(BOB, "bp:" + id + ym + ":0").edit().text()).contains("繳費：❌ 未轉帳");
        CallbackResult cancelled = press(BOB, "bo:" + id + ym + ":0");
        assertThat(cancelled.toast()).isEqualTo("已取消出帳");
        assertThat(cancelled.edit().text()).contains("帳單：⏳ 未出帳");
        assertThat(entries.findById(bill.getId()).orElseThrow().isDeleted()).isTrue();

        // 還沒出帳就按已轉帳：先出帳再標記
        press(BOB, "bp:" + id + ym + ":1");
        Entry auto = entries.findAll().stream().filter(e -> !e.isDeleted()).findFirst().orElseThrow();
        assertThat(auto.isPaid()).isTrue();
        assertThat(auto.getAmount()).isEqualByComparingTo("4100");
    }

    @Test
    void homeShowsRemainingForThreeMonthsAndPerCard() {
        YearMonth now = YearMonth.now(ZoneId.of("Asia/Taipei"));
        ledger.add(GROUP, ALICE, new BigDecimal("25000"), "房貸", ALICE, now.minusMonths(1).atDay(1), null);
        ledger.add(GROUP, BOB, new BigDecimal("19000"), "房租", BOB, now.atDay(1), null);
        long water = ledger.add(GROUP, BOB, new BigDecimal("500"), "水費", BOB, now.atDay(1), null).getId();
        ledger.setPaid(GROUP, water, true, BOB); // 已轉帳不算
        ledger.add(GROUP, BOB, new BigDecimal("9999"), "保險", BOB, now.plusMonths(2).atDay(1), null); // 三個月以外不顯示

        Reply home = say(ALICE, "/menu");
        assertThat(home.text()).startsWith("〔A1〕📒 <b>記帳首頁</b>").contains("💰 <b>剩餘應繳</b>",
                "上月 " + MONTH.format(now.minusMonths(1)) + "　<b>25,000</b>", "本月 " + MONTH.format(now) + "　<b>19,000</b>",
                "下月 " + MONTH.format(now.plusMonths(1)) + "　<b>0</b>", "還沒有信用卡", "👇 按月份看剩餘明細")
                .doesNotContain("9,999", "📍");
        // 不是 0 的月份才有明細按鈕
        String prevYm = YYYYMM.format(now.minusMonths(1)), nowYm = YYYYMM.format(now);
        assertThat(data(home)).containsExactly("rm:" + prevYm, "rm:" + nowYm, "ov", "cfg", "rc", "ask:add");
        // 按鈕只有文字，金額都在訊息裡；月份按鈕排成一列
        assertThat(home.keyboard().get(0)).extracting(Button::text).containsExactly("💰 上月明細", "💰 本月明細");
        assertThat(home.keyboard().get(2)).extracting(Button::text).containsExactly("🔁 週期性支出", "➕ 新增單筆支付");

        // 信用卡：分期每月 1,000（上月起 12 期）+ 本月消費 3,000，依結帳月份算進那個月
        BankCard ctbc = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        BankCard taishin = bank.addCard(GROUP, BOB, "台新", 12, 26);
        bank.addInstallment(GROUP, ctbc.getId(), ALICE, "iPhone", new BigDecimal("1000"), 12, 1, now.minusMonths(1));
        bank.addCharge(GROUP, ctbc.getId(), BOB, "全聯", new BigDecimal("3000"), now);
        home = say(BOB, "/menu");
        assertThat(home.text()).contains(MONTH.format(now.minusMonths(1)) + "　<b>26,000</b>",
                MONTH.format(now) + "　<b>23,000</b>", MONTH.format(now.plusMonths(1)) + "　<b>1,000</b>");
        assertThat(data(home)).startsWith("rm:" + prevYm, "rm:" + nowYm, "rm:" + YYYYMM.format(now.plusMonths(1)));
        // 卡片顯示分期餘額：目前這期起還沒轉帳的全部期數（消費不算）
        YearMonth open = ctbc.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        int left = 12 - (int) java.time.temporal.ChronoUnit.MONTHS.between(now.minusMonths(1), open);
        assertThat(home.text()).contains("• 中信　分期餘額 <b>" + String.format("%,d", left * 1000) + "</b>",
                "• 台新　無分期餘額", "按卡片看分期、當月消費與出帳");
        assertThat(home.keyboard().get(0)).extracting(Button::text).containsExactly("💰 上月明細", "💰 本月明細", "💰 下月明細");
        assertThat(home.keyboard().get(1)).extracting(Button::text).containsExactly("💳 中信", "💳 台新");
        assertThat(home.keyboard().get(1).get(0).data())
                .isEqualTo("bc:" + ctbc.getId() + ":" + YYYYMM.format(ctbc.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")))));

        // 出帳後改算帳單；轉帳後扣掉
        bank.generateBill(GROUP, ctbc.getId(), ALICE, now);
        assertThat(say(BOB, "/menu").text()).contains(MONTH.format(now) + "　<b>23,000</b>");
        press(ALICE, "bp:" + ctbc.getId() + ":" + YYYYMM.format(now) + ":1");
        home = say(BOB, "/menu");
        assertThat(home.text()).contains(MONTH.format(now) + "　<b>19,000</b>");

        // 目前這期轉帳後扣掉一期
        String openYm = YYYYMM.format(open);
        press(ALICE, "bp:" + ctbc.getId() + ":" + openYm + ":1");
        assertThat(say(BOB, "/menu").text()).contains("• 中信　分期餘額 <b>" + String.format("%,d", (left - 1) * 1000) + "</b>");
        press(ALICE, "bp:" + ctbc.getId() + ":" + openYm + ":0");

        // 更早已出帳、還沒轉帳的那期分期也算進餘額
        bank.addInstallment(GROUP, taishin.getId(), BOB, "冰箱", new BigDecimal("500"), 3, 3, open.minusMonths(3));
        bank.generateBill(GROUP, taishin.getId(), BOB, open.minusMonths(5));
        assertThat(say(BOB, "/menu").text()).contains("• 台新　分期餘額 <b>500</b>");
    }

    @Test
    void remainingMonthButtonOpensDetail() {
        YearMonth now = YearMonth.now(ZoneId.of("Asia/Taipei"));
        String ym = YYYYMM.format(now);
        long rent = ledger.add(GROUP, BOB, new BigDecimal("19000"), "房租", BOB, now.atDay(1), null).getId();
        long water = ledger.add(GROUP, BOB, new BigDecimal("500"), "水費", BOB, now.atDay(1), null).getId();
        ledger.setPaid(GROUP, water, true, BOB);
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("1000"), 12, 1, now);
        bank.addCharge(GROUP, card.getId(), ALICE, "全聯", new BigDecimal("3000"), now);

        Reply detail = press(BOB, "rm:" + ym).edit();
        assertThat(detail.text()).startsWith("〔A2〕💰 <b>" + MONTH.format(now) + " 剩餘應繳</b>　<b>23,000</b>")
                .contains("❌ <b>未轉帳</b>｜1 筆", "<b>房租</b>", "⏳ <b>信用卡未出帳</b>", "• <b>中信</b>　應繳 <b>4,000</b>")
                .doesNotContain("水費");
        String back = "rm:" + ym;
        assertThat(data(detail)).containsExactly("e:" + rent + ":" + back, "bc:" + card.getId() + ":" + ym, "menu");

        // A2 → C1：返回回到 A2；轉帳、編輯後也一樣
        Reply item = press(BOB, "e:" + rent + ":" + back).edit();
        assertThat(item.text()).startsWith("〔C1〕");
        assertThat(data(item)).containsExactly("pay:" + rent + ":1:" + back, "ed:" + rent + ":" + back, back, "menu");
        assertThat(item.keyboard().get(2).get(0).text()).isEqualTo("⬅️ 返回明細");
        assertThat(press(BOB, back).edit().text()).startsWith("〔A2〕");
        Reply edit = press(BOB, "a:" + rent + ":+100:" + back).edit();
        assertThat(data(edit)).contains("a:" + rent + ":+100:" + back, "e:" + rent + ":" + back);
        press(BOB, "a:" + rent + ":-100:" + back);
        Reply paid = press(BOB, "pay:" + rent + ":1:" + back).edit();
        assertThat(data(paid)).contains("pay:" + rent + ":0:" + back, back);
        press(BOB, "pay:" + rent + ":0:" + back);

        // 出帳後卡費變成未轉帳項目；全部轉完顯示完成
        bank.generateBill(GROUP, card.getId(), ALICE, now);
        Reply billed = press(BOB, "rm:" + ym).edit();
        assertThat(billed.text()).contains("❌ <b>未轉帳</b>｜2 筆", "中信卡費").doesNotContain("信用卡未出帳");
        entries.findAll().forEach(e -> { if (!e.isPaid()) ledger.setPaid(GROUP, e.getId(), true, BOB); });
        assertThat(press(BOB, "rm:" + ym).edit().text()).contains("🎉 這個月都轉完了！");
        assertThat(data(say(BOB, "/menu"))).doesNotContain("rm:" + ym);
    }

    @Test
    void unpaidListShowsCardBillsNotYetBilled() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        YearMonth open = card.openMonth(LocalDate.now(ZoneId.of("Asia/Taipei")));
        String ym = YYYYMM.format(open);
        bank.addInstallment(GROUP, card.getId(), ALICE, "iPhone", new BigDecimal("2000"), 12, 1, open);
        bank.addCharge(GROUP, card.getId(), ALICE, null, new BigDecimal("500"), open);

        Reply list = press(BOB, "st:u:0").edit();
        assertThat(list.text()).contains("💳 <b>信用卡帳單</b>", "<b>中信</b> " + MONTH.format(open),
                "💰 應繳 <b>2,500</b> 元・📦 分期 <b>2,000</b>・🧾 當月 <b>500</b>");
        assertThat(data(list)).contains("bg:" + card.getId() + ":" + ym + ":u");
        assertThat(list.keyboard()).anySatisfy(row -> assertThat(row.get(0).text()).isEqualTo("🧾 出帳 中信 " + MONTH.format(open) + " 2,500"));

        CallbackResult r = press(BOB, "bg:" + card.getId() + ":" + ym + ":u");
        assertThat(r.toast()).isEqualTo("已出帳 2,500");
        assertThat(r.edit().text()).doesNotContain("💳 <b>信用卡帳單</b>");
        assertThat(entries.findAll()).singleElement().satisfies(e -> assertThat(e.getAmount()).isEqualByComparingTo("2500"));
    }

    @Test
    void cardCommandAndOldButtons() {
        BankCard card = bank.addCard(GROUP, ALICE, "中信", 3, 18);
        assertThat(say(BOB, "/card").text()).startsWith("〔D1〕⚙️ <b>設定</b>｜信用卡").contains("<b>中信</b>");
        assertThat(press(BOB, "bm:" + card.getId()).edit().text()).startsWith("〔D2〕"); // 舊的管理按鈕到帳單
        assertThat(press(BOB, "mo:202612").alert()).isTrue(); // 已移除的月份總帳
        assertThat(say(BOB, "/help").text()).contains("新增單筆支付");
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
