package com.billbot.bot;

import com.billbot.bot.Reply.Button;
import com.billbot.domain.BankCard;
import com.billbot.domain.CardItem;
import com.billbot.domain.Entry;
import com.billbot.service.Amounts;
import com.billbot.service.BankService;
import com.billbot.service.BankService.BillResult;
import com.billbot.service.BankService.Statement;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.billbot.bot.Views.btn;
import static com.billbot.bot.Views.home;

/**
 * 「💳 銀行帳單」：設定銀行卡（結帳日、繳費期限），記錄分期與每期新增消費。
 *
 * <p>按鈕 callback data：
 * <pre>
 * bk                       按的人自己的銀行卡
 * bc:{cardId}[:{yyyyMM}]   某張卡某期帳單（不填月份 = 目前這期）
 * bg:{cardId}:{yyyyMM}     產生 / 更新該期帳單
 * bi:{itemId}:{yyyyMM}     刪除分期 / 消費的確認；bix:... 確定刪除
 * bd:{cardId}              刪除銀行卡的確認；bdx:{cardId} 確定刪除
 * ask:card                 新增銀行卡（打字回覆）
 * ask:inst:{cardId}:{yyyyMM} / ask:chg:{cardId}:{yyyyMM}   新增分期 / 新增消費（打字回覆）
 * ask:cday:{cardId}        修改結帳日 / 繳費期限（打字回覆）
 * </pre>
 */
@Component
public class BankHandler {

    static final String CARD_PROMPT = "💳 新增銀行卡";
    private static final Pattern INST_PROMPT = Pattern.compile("^💳 #(\\d+) (\\d{4})/(\\d{2}) 新增分期");
    private static final Pattern CHARGE_PROMPT = Pattern.compile("^💳 #(\\d+) (\\d{4})/(\\d{2}) 新增消費");
    private static final Pattern DAYS_PROMPT = Pattern.compile("^💳 #(\\d+) 修改日期");
    private static final Pattern INTEGER = Pattern.compile("\\d{1,3}");

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final BankService bank;
    private final LedgerService ledger;
    private final Views views;

    public BankHandler(BankService bank, LedgerService ledger, Views views) {
        this.bank = bank;
        this.ledger = ledger;
        this.views = views;
    }

    // ---- 按鈕 ----

    public CallbackResult handle(CallbackEvent ev, String[] p) {
        long chat = ev.chatId();
        return switch (p[0]) {
            case "bk" -> CallbackResult.edit(cards(chat, ev.fromId()));
            case "bc" -> {
                BankCard c = bank.card(chat, num(p, 1));
                yield CallbackResult.edit(statement(c, p.length > 2 ? month(p[2]) : openMonth(c), null));
            }
            case "bg" -> {
                YearMonth m = month(p, 2);
                BillResult r = bank.generateBill(chat, num(p, 1), ev.fromId(), m);
                BankCard c = bank.card(chat, num(p, 1));
                yield CallbackResult.edit(billToast(r), statement(c, m, null));
            }
            case "bi" -> CallbackResult.edit(itemConfirm(chat, num(p, 1), month(p, 2)));
            case "bix" -> {
                CardItem item = bank.deleteItem(chat, num(p, 1), ev.fromId());
                BankCard c = bank.card(chat, item.getCardId());
                yield CallbackResult.edit("已刪除", statement(c, month(p, 2), "🗑 已刪除：" + itemLabel(item, month(p, 2))));
            }
            case "bd" -> {
                BankCard c = bank.card(chat, num(p, 1));
                yield CallbackResult.edit(Reply.withButtons("確定要刪除銀行卡「" + c.getName() + "」嗎？\n"
                                + "已產生的帳單會保留在清單裡，分期與消費紀錄不再顯示。",
                        List.of(List.of(btn("🗑 確定刪除", "bdx:" + c.getId()), btn("取消", "bc:" + c.getId())))));
            }
            case "bdx" -> {
                BankCard c = bank.deleteCard(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit("已刪除", Reply.withButtons("🗑 已刪除銀行卡「" + c.getName() + "」",
                        List.of(List.of(btn("💳 我的銀行卡", "bk"), home()))));
            }
            default -> CallbackResult.error("這個按鈕已失效，請重新開啟 /menu");
        };
    }

    /** ask:card / ask:inst / ask:chg / ask:cday：送出需要打字回覆的提示。 */
    public Reply prompt(CallbackEvent ev, String[] p, String mention) {
        String who = mention == null ? "" : mention + " ";
        boolean selective = mention != null;
        return switch (p[1]) {
            case "card" -> Reply.prompt(CARD_PROMPT + "\n" + who
                    + "請「回覆這則訊息」輸入：名稱 結帳日 繳費期限\n"
                    + "例：中信 3 18（每月 3 號結帳、18 號前繳費；期限比結帳日早就算下個月）", "中信 3 18", selective);
            case "inst" -> {
                BankCard c = bank.card(ev.chatId(), num(p, 2));
                String m = MONTH.format(month(p, 3));
                yield Reply.prompt("💳 #" + c.getId() + " " + m + " 新增分期\n" + who
                        + c.getName() + "：請「回覆這則訊息」輸入：項目 每期金額 總期數 目前第幾期\n"
                        + "例：iPhone 2000 12 3（" + m + " 帳單是第 3 期）", "iPhone 2000 12 3", selective);
            }
            case "chg" -> {
                BankCard c = bank.card(ev.chatId(), num(p, 2));
                String m = MONTH.format(month(p, 3));
                yield Reply.prompt("💳 #" + c.getId() + " " + m + " 新增消費\n" + who
                        + c.getName() + " " + m + " 帳單：請「回覆這則訊息」輸入：金額 項目\n"
                        + "例：3500 全聯", "3500 全聯", selective);
            }
            case "cday" -> {
                BankCard c = bank.card(ev.chatId(), num(p, 2));
                yield Reply.prompt("💳 #" + c.getId() + " 修改日期\n" + who
                        + c.getName() + " 目前每月 " + c.getStatementDay() + " 號結帳、" + c.getDueDay() + " 號前繳費\n"
                        + "請「回覆這則訊息」輸入：結帳日 繳費期限，例：3 18", "3 18", selective);
            }
            default -> throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        };
    }

    // ---- 打字回覆 ----

    /** 若是回覆銀行卡的提示就處理，否則 empty。 */
    public Optional<Reply> answer(IncomingMessage msg, String promptText) {
        String input = msg.text().trim();
        long chat = msg.chatId();
        long user = msg.fromId();

        if (promptText.startsWith(CARD_PROMPT)) {
            String[] t = tokens(input, 3, "名稱 結帳日 繳費期限，例：中信 3 18");
            BankCard c = bank.addCard(chat, user, join(t, 0, t.length - 2),
                    integer(t[t.length - 2], "結帳日"), integer(t[t.length - 1], "繳費期限"));
            return Optional.of(statement(c, openMonth(c), "✅ 已新增銀行卡「" + c.getName() + "」"));
        }
        Matcher m = INST_PROMPT.matcher(promptText);
        if (m.find()) {
            YearMonth month = YearMonth.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            String[] t = tokens(input, 4, "項目 每期金額 總期數 目前第幾期，例：iPhone 2000 12 3");
            int n = t.length;
            CardItem item = bank.addInstallment(chat, Long.parseLong(m.group(1)), user, join(t, 0, n - 3),
                    Amounts.parsePositive(t[n - 3]), integer(t[n - 2], "總期數"), integer(t[n - 1], "目前期數"), month);
            BankCard c = bank.card(chat, item.getCardId());
            return Optional.of(statement(c, month, "✅ 已新增分期：" + itemLabel(item, month)));
        }
        m = CHARGE_PROMPT.matcher(promptText);
        if (m.find()) {
            YearMonth month = YearMonth.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            String[] parts = input.split("\\s+", 2);
            CardItem item = bank.addCharge(chat, Long.parseLong(m.group(1)), user,
                    parts.length > 1 ? parts[1] : null, Amounts.parsePositive(parts[0]), month);
            BankCard c = bank.card(chat, item.getCardId());
            return Optional.of(statement(c, month, "✅ 已新增消費：" + itemLabel(item, month)));
        }
        m = DAYS_PROMPT.matcher(promptText);
        if (m.find()) {
            String[] t = tokens(input, 2, "結帳日 繳費期限，例：3 18");
            BankCard c = bank.setDays(chat, Long.parseLong(m.group(1)), user,
                    integer(t[0], "結帳日"), integer(t[1], "繳費期限"));
            return Optional.of(statement(c, openMonth(c), "✅ 已改為每月 " + c.getStatementDay() + " 號結帳、"
                    + c.getDueDay() + " 號前繳費（已產生的帳單期限不會變）"));
        }
        return Optional.empty();
    }

    // ---- 畫面 ----

    /** 某人的銀行卡列表。 */
    public Reply cards(long chatId, long ownerId) {
        List<BankCard> cards = bank.cardsOf(chatId, ownerId);
        String who = ledger.memberLabel(chatId, ownerId);
        List<List<Button>> kb = new ArrayList<>();
        StringBuilder sb = new StringBuilder("💳 " + who + " 的銀行卡\n");
        if (cards.isEmpty()) {
            sb.append("\n還沒有設定銀行卡，按「➕ 新增銀行卡」開始。\n設定好結帳日與繳費期限後，就能記錄分期與每月新增的消費，結帳後自動產生帳單。");
        }
        for (BankCard c : cards) {
            YearMonth open = openMonth(c);
            Statement s = bank.statement(c, open);
            sb.append("\n• ").append(c.getName()).append("｜").append(daysText(c));
            kb.add(List.of(btn("💳 " + c.getName() + "　" + MONTH.format(open) + " 帳單 " + Amounts.format(s.total()),
                    "bc:" + c.getId())));
        }
        kb.add(List.of(btn("➕ 新增銀行卡", "ask:card")));
        kb.add(List.of(home()));
        return Reply.withButtons(sb.toString(), kb);
    }

    /** 某張卡某期帳單的明細。 */
    public Reply statement(BankCard c, YearMonth month, String head) {
        Statement s = bank.statement(c, month);
        String ym = YYYYMM.format(month);
        StringBuilder sb = new StringBuilder();
        if (head != null) sb.append(head).append("\n\n");
        sb.append("💳 ").append(c.getName()).append("｜").append(MONTH.format(month)).append(" 帳單\n")
                .append("結帳日 ").append(views.shortDate(c.statementDate(month)))
                .append("・繳費期限 ").append(views.shortDate(c.dueDate(month))).append("\n")
                .append("狀態：").append(status(s)).append("\n");

        if (s.isEmpty()) {
            sb.append("\n這期還沒有分期或新增消費");
        } else {
            if (!s.installments().isEmpty()) {
                sb.append("\n📦 分期\n");
                for (CardItem i : s.installments()) sb.append("• ").append(itemLabel(i, month)).append("\n");
            }
            if (!s.charges().isEmpty()) {
                sb.append("\n🛒 本期新增\n");
                for (CardItem i : s.charges()) sb.append("• ").append(itemLabel(i, month)).append("\n");
            }
            sb.append("──────────\n合計：").append(Amounts.format(s.total()));
        }

        List<List<Button>> kb = new ArrayList<>();
        for (CardItem i : s.installments()) kb.add(List.of(btn("🗑 " + shortLabel(i), "bi:" + i.getId() + ":" + ym)));
        for (CardItem i : s.charges()) kb.add(List.of(btn("🗑 " + shortLabel(i), "bi:" + i.getId() + ":" + ym)));
        kb.add(List.of(btn("➕ 分期", "ask:inst:" + c.getId() + ":" + ym), btn("➕ 本期新增", "ask:chg:" + c.getId() + ":" + ym)));
        kb.add(List.of(btn("◀️ " + MONTH.format(month.minusMonths(1)), "bc:" + c.getId() + ":" + YYYYMM.format(month.minusMonths(1))),
                btn(MONTH.format(month.plusMonths(1)) + " ▶️", "bc:" + c.getId() + ":" + YYYYMM.format(month.plusMonths(1)))));
        List<Button> billRow = new ArrayList<>();
        if (s.bill().isPresent()) {
            Entry e = s.bill().get();
            if (!e.isPaid() && e.getAmount().compareTo(s.total()) != 0) billRow.add(btn("🔄 更新帳單", "bg:" + c.getId() + ":" + ym));
            billRow.add(btn("🧾 查看帳單", "e:" + e.getId()));
        } else if (!s.isEmpty()) {
            billRow.add(btn("🧾 產生帳單", "bg:" + c.getId() + ":" + ym));
        }
        if (!billRow.isEmpty()) kb.add(billRow);
        kb.add(List.of(btn("⚙️ 修改日期", "ask:cday:" + c.getId()), btn("🗑 刪除此卡", "bd:" + c.getId())));
        kb.add(List.of(btn("⬅️ 我的銀行卡", "bk"), home()));
        return Reply.withButtons(sb.toString().trim(), kb);
    }

    private Reply itemConfirm(long chatId, long itemId, YearMonth month) {
        CardItem i = bank.item(chatId, itemId);
        String what = i.isInstallment()
                ? "分期「" + itemLabel(i, month) + "」？\n（整筆分期都會刪除，已結帳但未轉帳的帳單金額會跟著更新）"
                : "消費「" + itemLabel(i, month) + "」？";
        String ym = YYYYMM.format(month);
        return Reply.withButtons("確定要刪除" + what,
                List.of(List.of(btn("🗑 確定刪除", "bix:" + itemId + ":" + ym), btn("取消", "bc:" + i.getCardId() + ":" + ym))));
    }

    private String status(Statement s) {
        if (s.bill().isPresent()) {
            Entry e = s.bill().get();
            String paid = e.isPaid() ? Views.PAID + " 已轉帳" : Views.UNPAID + " 未轉帳";
            String diff = !e.isPaid() && e.getAmount().compareTo(s.total()) != 0
                    ? "（帳單 " + Amounts.format(e.getAmount()) + "，與明細不同）" : "";
            return "🧾 已產生帳單・" + paid + diff;
        }
        if (s.closed()) return "🔒 已結帳・尚未產生帳單";
        return "⏳ 未結帳（結帳後自動產生帳單）";
    }

    private static String billToast(BillResult r) {
        if (r.entry() == null) return r.before() == null ? "這期沒有任何項目" : "這期已沒有項目，帳單已刪除";
        if (r.created()) return "已產生帳單 " + Amounts.format(r.entry().getAmount());
        return r.before().compareTo(r.entry().getAmount()) == 0 ? "帳單金額沒有變動"
                : "已更新帳單 " + Amounts.format(r.before()) + " → " + Amounts.format(r.entry().getAmount());
    }

    /** iPhone　2,000（第 3/12 期） / 全聯　3,500 */
    static String itemLabel(CardItem i, YearMonth month) {
        String note = i.getNote() == null ? (i.isInstallment() ? "分期" : "消費") : i.getNote();
        String label = note + "　" + Amounts.format(i.getAmount());
        if (i.isInstallment()) label += "（第 " + i.periodIn(month) + "/" + i.getTotalPeriods() + " 期）";
        return label;
    }

    private static String shortLabel(CardItem i) {
        String note = i.getNote() == null ? (i.isInstallment() ? "分期" : "消費") : i.getNote();
        String label = note + "　" + Amounts.format(i.getAmount()) + (i.isInstallment() ? " ×" + i.getTotalPeriods() : "");
        return label.length() > 36 ? label.substring(0, 36) + "…" : label;
    }

    private static String daysText(BankCard c) {
        boolean nextMonth = c.getDueDay() <= c.getStatementDay();
        return "每月 " + c.getStatementDay() + " 號結帳・" + (nextMonth ? "次月 " : "") + c.getDueDay() + " 號前繳費";
    }

    private YearMonth openMonth(BankCard c) {
        return c.openMonth(bank.today());
    }

    // ---- 解析 ----

    private static String[] tokens(String input, int min, String usage) {
        String[] t = input.trim().split("\\s+");
        if (t.length < min) throw new BotException("請輸入：" + usage);
        return t;
    }

    private static String join(String[] t, int from, int to) {
        return String.join(" ", Arrays.copyOfRange(t, from, to));
    }

    private static int integer(String s, String what) {
        if (!INTEGER.matcher(s).matches()) throw new BotException(what + "要是數字：「" + s + "」");
        return Integer.parseInt(s);
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s, YYYYMM);
        } catch (RuntimeException e) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
    }

    private static YearMonth month(String[] p, int i) {
        if (p.length <= i) throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        return month(p[i]);
    }

    private static long num(String[] p, int i) {
        try {
            return Long.parseLong(p[i]);
        } catch (RuntimeException e) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
    }
}
