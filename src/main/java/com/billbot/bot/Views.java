package com.billbot.bot;

import com.billbot.bot.Reply.Button;
import com.billbot.domain.BankCard;
import com.billbot.domain.Entry;
import com.billbot.domain.EntryChange;
import com.billbot.service.Amounts;
import com.billbot.service.BankService;
import com.billbot.service.BankService.Statement;
import com.billbot.service.LedgerService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 各個畫面（文字 + 按鈕）。按鈕的 callback data 格式見 {@link CallbackHandler}。
 *
 * <p>項目一律以「提交人｜項目｜金額｜已轉帳｜變更時間」呈現，已轉帳用 ✅ / ❌ 表示。
 */
@Component
public class Views {

    static final int PAGE_SIZE = 8;
    /** 項目詳情頁的快速增減金額。 */
    static final int[] QUICK_STEPS = {100, 500, 1000};

    /** 舊版「記一筆」打字提示的開頭；已送出的舊提示仍可回覆。 */
    static final String ADD_PROMPT = "➕ 記一筆";
    static final String ADJUST_PROMPT = "自訂增減";
    static final String SET_PROMPT = "設定金額";

    static final String PAID = "✅";
    /** 區塊分隔線。 */
    static final String SECTION = "━━━━━━━━━━━━";
    static final String UNPAID = "❌";

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final LedgerService ledger;
    private final BankService bank;
    private final Clock clock;
    private final DateTimeFormatter timeFormat;

    public Views(LedgerService ledger, BankService bank, Clock clock) {
        this.ledger = ledger;
        this.bank = bank;
        this.clock = clock;
        this.timeFormat = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(clock.getZone());
    }

    static String formatMonth(LocalDate month) {
        return month == null ? "-" : MONTH.format(month);
    }

    static String formatDate(LocalDate date) {
        return date == null ? "-" : DATE.format(date);
    }

    /** 未轉帳且已超過繳費期限。 */
    boolean overdue(Entry e) {
        return !e.isPaid() && e.getDueDate() != null && e.getDueDate().isBefore(LocalDate.now(clock));
    }

    private String dueText(Entry e) {
        if (e.getDueDate() == null) return "-";
        return formatDate(e.getDueDate()) + (overdue(e) ? " ⚠️逾期" : "");
    }

    // ---- 格式 ----

    static String icon(boolean paid) {
        return paid ? PAID : UNPAID;
    }

    static String statusName(boolean paid) {
        return paid ? "已轉帳" : "未轉帳";
    }

    static String code(boolean paid) {
        return paid ? "p" : "u";
    }

    /** 清單排序：有期限的依期限先後，沒期限的放最後，同一天依編號。 */
    static final Comparator<Entry> BY_DUE = Comparator
            .comparing(Entry::getDueDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Entry::getId);

    /**
     * 清單中的一張卡片（Telegram HTML）：
     * <pre>
     * 📌 <b>中信信用卡費</b>（2026/11）
     * 　💰 <b>79,454</b> 元・📅 12/12
     * </pre>
     */
    String card(Entry e) {
        String mark = e.isPaid() ? PAID : overdue(e) ? "⚠️" : e.getCardId() != null ? "💳" : "📌";
        String month = e.getBillingMonth() == null ? "" : "（" + formatMonth(e.getBillingMonth()) + "）";
        String due = e.getDueDate() == null ? "📅 無期限"
                : overdue(e) ? "<b>📅 " + shortDate(e.getDueDate()) + " 已逾期</b>"
                : "📅 " + shortDate(e.getDueDate());
        return mark + " <b>" + Reply.escape(noteOf(e)) + "</b>" + month + "\n"
                + "　💰 <b>" + Amounts.format(e.getAmount()) + "</b> 元・" + due;
    }

    /** 今年的日期只顯示月/日，其他年份顯示完整日期。 */
    String shortDate(LocalDate date) {
        return date.getYear() == LocalDate.now(clock).getYear()
                ? DateTimeFormatter.ofPattern("MM/dd").format(date) : formatDate(date);
    }

    /** 清單標題列：❌ 未轉帳｜3 筆｜合計 110,454 */
    private static String listHeader(boolean paid, List<Entry> items) {
        return icon(paid) + " " + statusName(paid) + "｜" + items.size() + " 筆｜合計 <b>"
                + Amounts.format(sum(items)) + "</b>";
    }

    /** 卡片清單內文（含標題、分頁內的卡片、尚未產生的信用卡帳單、提示）。 */
    private String cards(String title, List<Entry> page, List<Statement> pending, boolean withOwner) {
        StringBuilder sb = new StringBuilder(title).append("\n");
        for (Entry e : page) sb.append("\n").append(card(e)).append("\n");
        if (!pending.isEmpty()) {
            sb.append("\n💳 <b>信用卡帳單</b>\n");
            for (Statement s : pending) sb.append(pendingLine(s, withOwner)).append("\n");
        }
        return sb.append("\n👇 點選項目可以修改或標記轉帳").toString();
    }

    /**
     * 每家銀行一行，明細（分期 / 總帳）點進去才看得到：
     * <pre>
     * 　PSE Enoch <b>聯邦</b> 2026/12・出帳 12/17・繳費 01/02
     * 　　💰 <b>41,500</b> 元・📦 分期 <b>26,833</b>
     * </pre>
     */
    private String pendingLine(Statement s, boolean withOwner) {
        String who = withOwner ? Reply.escape(ledger.memberLabel(s.card().getChatId(), s.card().getOwnerId())) + " " : "";
        StringBuilder sb = new StringBuilder("　" + who + "<b>" + Reply.escape(s.card().getName()) + "</b> "
                + formatMonth(s.month().atDay(1))
                + "・出帳 " + shortDate(s.card().statementDate(s.month()))
                + "・繳費 " + shortDate(s.card().dueDate(s.month())));
        return withAmounts(sb, s);
    }

    /** 月份總覽用：　PSE Enoch <b>中信</b>・⏳ 未出帳 12/26・繳費 01/12 */
    private String statementLine(Statement s, boolean withOwner) {
        String who = withOwner ? Reply.escape(ledger.memberLabel(s.card().getChatId(), s.card().getOwnerId())) + " " : "";
        String status = s.closed() ? "📭 已出帳 " : "⏳ 未出帳 ";
        StringBuilder sb = new StringBuilder("　" + who + "<b>" + Reply.escape(s.card().getName()) + "</b>・"
                + status + shortDate(s.card().statementDate(s.month()))
                + "・繳費 " + shortDate(s.card().dueDate(s.month())));
        return withAmounts(sb, s);
    }

    private static String withAmounts(StringBuilder sb, Statement s) {
        List<String> parts = new ArrayList<>();
        parts.add(s.hasCharges() ? "💰 <b>" + Amounts.format(s.total()) + "</b> 元" : "💰 總帳未記錄");
        if (!s.installments().isEmpty()) parts.add("📦 分期 <b>" + Amounts.format(s.installmentTotal()) + "</b>");
        return sb.append("\n　　").append(String.join("・", parts)).toString();
    }

    /**
     * 有記總帳的期數一顆「🧾 產生」按鈕，產生後回到同一個清單（u = 群組未轉帳、l = 個人未轉帳）；
     * 只有分期的期數則是「💳 查看」，可以進去記總帳。
     */
    private static void addPendingButtons(List<List<Button>> kb, List<Statement> pending, String back) {
        for (Statement s : pending) {
            String ym = s.month().format(DateTimeFormatter.ofPattern("yyyyMM"));
            String name = s.card().getName() + " " + formatMonth(s.month().atDay(1));
            kb.add(List.of(s.hasCharges()
                    ? btn("🧾 產生 " + name + " 帳單 " + Amounts.format(s.total()), "bg:" + s.card().getId() + ":" + ym + ":" + back)
                    : btn("💳 " + name, "bc:" + s.card().getId() + ":" + ym)));
        }
    }

    /** 單筆的完整資訊（多行）。 */
    public String block(Entry e) {
        return "提交人：" + ledger.memberLabel(e.getChatId(), e.getOwnerId()) + "\n"
                + "月份：" + formatMonth(e.getBillingMonth()) + "\n"
                + "項目：" + noteOf(e) + "\n"
                + "金額：" + Amounts.format(e.getAmount()) + "\n"
                + "繳費期限：" + dueText(e) + "\n"
                + "已轉帳：" + icon(e.isPaid()) + "\n"
                + "變更者：" + ledger.memberLabel(e.getChatId(), ledger.lastChangedBy(e)) + "\n"
                + "變更時間：" + timeFormat.format(e.getChangedAt());
    }

    /** 新增成功的畫面。 */
    public Reply added(Entry e) {
        BigDecimal unpaid = ledger.total(e.getChatId(), e.getOwnerId(), false);
        String text = "📝 已記錄 #" + e.getId() + "\n" + block(e)
                + "\n\n" + ledger.memberLabel(e.getChatId(), e.getOwnerId()) + " 未轉帳合計：" + Amounts.format(unpaid);
        return Reply.withButtons(Reply.page("B6") + text, List.of(
                List.of(btn("標記已轉帳 " + PAID, "pay:" + e.getId() + ":1"), view(e.getId())),
                List.of(btn("➕ 再記一筆", "ask:add"), btn("📋 我的項目", "me")),
                List.of(home())));
    }

    // ---- 畫面 ----

    /**
     * 首頁：上個月、這個月、下個月的未轉帳合計，點月份看該月帳單；另外有「記一筆」與「設定」。
     * <pre>
     * 📒 <b>記帳首頁</b>
     * 11 月　❌ <b>79,454</b>
     * 📍 12 月　❌ <b>31,000</b>
     * 01 月　❌ <b>0</b>
     * </pre>
     */
    public Reply menu(long chatId, long viewerId) {
        LocalDate today = LocalDate.now(clock);
        // 群組裡大家的信用卡（自己的 + 別人公開的），按鈕只顯示銀行名稱
        List<BankCard> cards = bank.visibleCards(chatId, viewerId);
        StringBuilder sb = new StringBuilder("📒 <b>記帳首頁</b>\n" + SECTION + "\n💳 <b>信用卡</b>\n");
        sb.append(cards.isEmpty() ? "群組裡還沒有信用卡，按下方「➕ 新增信用卡」開始" : "👇 點卡片看本期分期總額與單筆消費總額");

        List<List<Button>> kb = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (BankCard c : cards) {
            YearMonth m = c.openMonth(today); // 本期：還沒結帳的那期
            BigDecimal left = bank.unpaidAmount(c); // 有未轉帳的金額就顯示剩餘
            row.add(btn("💳 " + c.getName() + (left.signum() > 0 ? "｜剩 " + Amounts.format(left) : ""),
                    "bc:" + c.getId() + ":" + m.format(YYYYMM)));
            if (row.size() == 2) { kb.add(row); row = new ArrayList<>(); }
        }
        if (!row.isEmpty()) kb.add(row);
        if (cards.isEmpty()) kb.add(List.of(btn("➕ 新增信用卡", "ba")));
        kb.add(List.of(btn("📊 總覽", "ov")));
        return Reply.htmlWithButtons(Reply.page("A1") + sb, kb);
    }

    /** 項目的帳單月份（沒有的看建立時間）。 */
    private YearMonth monthOf(Entry e) {
        return e.getBillingMonth() != null ? YearMonth.from(e.getBillingMonth())
                : YearMonth.from(e.getCreatedAt().atZone(clock.getZone()));
    }

    /** 群組清單要列的項目：本月的；未轉帳再加上之前月份還沒轉的。 */
    private List<Entry> forList(List<Entry> items, boolean paid, YearMonth now) {
        return items.stream().filter(e -> paid ? monthOf(e).equals(now) : !monthOf(e).isAfter(now)).toList();
    }

    /** 12 月；跨年的月份顯示 2027/01。 */
    private static String monthLabel(YearMonth m, YearMonth now) {
        return m.getYear() == now.getYear() ? m.getMonthValue() + " 月" : m.getYear() + "/" + String.format("%02d", m.getMonthValue());
    }

    /** 設定：信用卡與其他查詢功能。 */
    public Reply settings() {
        return Reply.htmlWithButtons(Reply.page("E1") + "⚙️ <b>設定</b>", List.of(
                List.of(btn("💳 信用卡", "bk"), btn("📅 月份總帳", "mo:" + YearMonth.now(clock).format(YYYYMM))),
                List.of(btn(UNPAID + " 未轉帳", "st:u:0"), btn(PAID + " 已轉帳", "st:p:0")),
                List.of(btn("📋 我的項目", "me"), btn("👥 查成員項目", "mem:0")),
                List.of(home())));
    }

    /**
     * 某個月份的帳單：該月的項目（房租、房貸、已產生的卡費…）+ 信用卡還沒產生帳單的那期（未出帳 / 已出帳）。
     */
    public Reply monthView(long chatId, long viewerId, YearMonth month) {
        String ym = month.format(YYYYMM);
        List<Statement> cards = bank.monthCards(chatId, month, viewerId);
        List<Entry> others = ledger.listByMonth(chatId, month).stream()
                .filter(e -> e.getCardId() == null)
                .sorted(Comparator.comparing(Entry::isPaid).thenComparing(BY_DUE)).toList();

        StringBuilder sb = new StringBuilder("📅 <b>" + formatMonth(month.atDay(1)) + " 帳單</b>\n");
        if (cards.isEmpty() && others.isEmpty()) sb.append("\n這個月還沒有帳單\n");
        if (!cards.isEmpty()) {
            sb.append("\n💳 <b>信用卡</b>\n<pre>銀行  結帳日  繳費期限  總帳");
            for (Statement s : cards) {
                sb.append("\n").append(Reply.escape(s.card().getName()))
                        .append("  ").append(shortDate(s.card().statementDate(s.month())))
                        .append("   ").append(shortDate(s.card().dueDate(s.month())))
                        .append("     ").append(s.hasCharges() ? Amounts.format(s.total()) : "－");
            }
            sb.append("</pre>\n");
        }
        if (!others.isEmpty()) {
            sb.append("\n🏠 <b>其他帳單</b>\n");
            for (Entry e : others) {
                sb.append(icon(e.isPaid())).append(" ").append(Reply.escape(noteOf(e)))
                        .append("　<b>").append(Amounts.format(e.getAmount())).append("</b>\n");
            }
        }

        List<List<Button>> kb = new ArrayList<>();
        for (Statement s : cards) {
            String who = s.card().getOwnerId() == viewerId ? "" : ledger.memberLabel(chatId, s.card().getOwnerId()) + " ";
            kb.add(List.of(btn("💳 " + who + s.card().getName() + " 明細", "bc:" + s.card().getId() + ":" + s.month().format(YYYYMM))));
        }
        if (!cards.isEmpty() || !others.isEmpty()) kb.add(List.of(btn("🧮 計算總帳單", "mt:" + ym)));
        kb.add(monthNav(month, "mo:"));
        kb.add(List.of(btn("➕ 記一筆", "ask:add"), home()));
        return Reply.htmlWithButtons(Reply.page("A2") + sb.toString().trim(), kb);
    }

    /** ② 總帳單：當月所有帳單（含還沒產生帳單的信用卡總帳）加總。 */
    public Reply monthTotal(long chatId, long viewerId, YearMonth month) {
        String ym = month.format(YYYYMM);
        List<Entry> items = monthEntries(chatId, month);
        List<Statement> unbilled = unbilledCards(chatId, month, viewerId);
        BigDecimal paid = sum(items.stream().filter(Entry::isPaid).toList());
        BigDecimal unpaid = sum(items.stream().filter(e -> !e.isPaid()).toList())
                .add(unbilled.stream().map(Statement::total).reduce(BigDecimal.ZERO, BigDecimal::add));

        StringBuilder sb = new StringBuilder("🧮 <b>" + formatMonth(month.atDay(1)) + " 總帳單</b>\n");
        if (items.isEmpty() && unbilled.isEmpty()) {
            sb.append("\n這個月還沒有帳單");
        } else {
            sb.append("<pre>轉帳  項目  金額");
            for (Entry e : items) {
                sb.append("\n").append(icon(e.isPaid())).append("  ").append(Reply.escape(noteOf(e)))
                        .append("  ").append(Amounts.format(e.getAmount()));
            }
            for (Statement s : unbilled) {
                sb.append("\n🧾  ").append(Reply.escape(s.card().billNote())).append("  ").append(Amounts.format(s.total()));
            }
            sb.append("</pre>\n💰 合計 <b>").append(Amounts.format(paid.add(unpaid))).append("</b>\n")
                    .append(PAID).append(" 已轉帳 <b>").append(Amounts.format(paid)).append("</b>｜")
                    .append(UNPAID).append(" 未轉帳 <b>").append(Amounts.format(unpaid)).append("</b>");
            if (!unbilled.isEmpty()) sb.append("\n🧾 = 信用卡帳單尚未產生");
        }
        List<List<Button>> kb = new ArrayList<>();
        if (!items.isEmpty() || !unbilled.isEmpty()) kb.add(List.of(btn("💸 確認逐筆轉帳", "mp:" + ym)));
        kb.add(List.of(btn("⬅️ 返回 " + formatMonth(month.atDay(1)), "mo:" + ym), home()));
        return Reply.htmlWithButtons(Reply.page("A3") + sb.toString(), kb);
    }

    /** ③ 逐筆轉帳：每一筆一顆按鈕，按了切換已轉帳 / 未轉帳；信用卡帳單還沒產生的先產生。 */
    public Reply monthPay(long chatId, long viewerId, YearMonth month) {
        String ym = month.format(YYYYMM);
        List<Entry> items = monthEntries(chatId, month);
        List<Statement> unbilled = unbilledCards(chatId, month, viewerId);
        List<Entry> unpaidItems = items.stream().filter(e -> !e.isPaid()).toList();

        StringBuilder sb = new StringBuilder("💸 <b>" + formatMonth(month.atDay(1)) + " 逐筆轉帳</b>\n")
                .append(UNPAID).append(" 未轉帳 ").append(unpaidItems.size()).append(" 筆 <b>")
                .append(Amounts.format(sum(unpaidItems))).append("</b>｜")
                .append(PAID).append(" 已轉帳 ").append(items.size() - unpaidItems.size()).append(" 筆\n");
        if (unpaidItems.isEmpty() && unbilled.isEmpty() && !items.isEmpty()) sb.append("\n🎉 這個月都轉完了！");
        else sb.append("\n👇 轉好一筆就按一下，再按一次可改回未轉帳");
        if (!unbilled.isEmpty()) sb.append("\n🧾 信用卡帳單要先產生才能標記轉帳");

        List<List<Button>> kb = new ArrayList<>();
        for (Entry e : items) {
            kb.add(List.of(btn(icon(e.isPaid()) + " " + buttonLabel(e),
                    "mx:" + e.getId() + ":" + (e.isPaid() ? 0 : 1) + ":" + ym)));
        }
        for (Statement s : unbilled) {
            kb.add(List.of(btn("🧾 產生 " + s.card().billNote() + " " + Amounts.format(s.total()),
                    "bg:" + s.card().getId() + ":" + s.month().format(YYYYMM) + ":p")));
        }
        kb.add(List.of(btn("⬅️ 總帳單", "mt:" + ym), home()));
        return Reply.htmlWithButtons(Reply.page("A4") + sb.toString(), kb);
    }

    private List<Entry> monthEntries(long chatId, YearMonth month) {
        return ledger.listByMonth(chatId, month).stream()
                .sorted(Comparator.comparing(Entry::isPaid).thenComparing(BY_DUE)).toList();
    }

    /** 有記總帳、但還沒產生帳單的信用卡。 */
    private List<Statement> unbilledCards(long chatId, YearMonth month, long viewerId) {
        return bank.monthCards(chatId, month, viewerId).stream()
                .filter(s -> s.bill().isEmpty() && s.hasCharges()).toList();
    }

    private List<Button> monthNav(YearMonth month, String prefix) {
        YearMonth now = YearMonth.now(clock);
        return List.of(btn("◀️ " + monthLabel(month.minusMonths(1), now), prefix + month.minusMonths(1).format(YYYYMM)),
                btn(monthLabel(month.plusMonths(1), now) + " ▶️", prefix + month.plusMonths(1).format(YYYYMM)));
    }

    /** 群組中所有某種轉帳狀態的項目。 */
    /** E2 某個月份（例：上月）的未轉帳 / 已轉帳，只列帳單月份是那個月的項目。 */
    public Reply monthStatusList(long chatId, boolean paid, int page, YearMonth month) {
        String prefix = "sm:" + month.format(YYYYMM) + ":";
        List<Entry> items = ledger.listByStatus(chatId, paid).stream().filter(e -> monthOf(e).equals(month)).sorted(BY_DUE).toList();
        int otherCount = (int) ledger.listByStatus(chatId, !paid).stream().filter(e -> monthOf(e).equals(month)).count();
        List<List<Button>> kb = new ArrayList<>();
        kb.add(tabs(paid, items.size(), otherCount, prefix));
        List<Button> back = List.of(btn("⬅️ 總覽", "ov"), home());
        if (items.isEmpty()) {
            kb.add(back);
            return Reply.withButtons(Reply.page("E2") + "📅 " + formatMonth(month.atDay(1)) + "\n"
                    + icon(paid) + " 這個月沒有" + statusName(paid) + "的項目", kb);
        }
        Page p = Page.of(items.size(), page);
        List<Entry> shown = items.subList(p.from, p.to);
        for (Entry e : shown) kb.add(List.of(btn(buttonLabel(e), "e:" + e.getId())));
        addPager(kb, p, prefix + code(paid) + ":");
        kb.add(back);
        return Reply.htmlWithButtons(Reply.page("E2") + cards("📅 <b>" + formatMonth(month.atDay(1)) + "</b>\n"
                + listHeader(paid, items), shown, List.of(), true), kb);
    }

    public Reply statusList(long chatId, long viewerId, boolean paid, int page) {
        // 本月（帳單月份）的項目；未轉帳另外保留之前月份還沒轉的，避免漏掉
        YearMonth now = YearMonth.now(clock);
        List<Entry> items = forList(ledger.listByStatus(chatId, paid), paid, now);
        int otherCount = forList(ledger.listByStatus(chatId, !paid), !paid, now).size();
        long overdue = items.stream().filter(e -> monthOf(e).isBefore(now)).count();
        List<Statement> pending = paid ? List.of() : bank.pendingStatements(chatId, null, viewerId);
        List<List<Button>> kb = new ArrayList<>();
        kb.add(tabs(paid, items.size(), otherCount, "st:"));

        if (items.isEmpty() && pending.isEmpty()) {
            kb.add(paid ? List.of(home()) : List.of(btn("💳 信用卡", "bk"), home()));
            return Reply.withButtons(Reply.page("E2") + "📅 " + formatMonth(now.atDay(1)) + "\n"
                    + icon(paid) + " 本月沒有" + statusName(paid) + "的項目", kb);
        }
        items = items.stream().sorted(BY_DUE).toList();
        Page p = Page.of(items.size(), page);
        List<Entry> shown = items.subList(p.from, p.to);
        for (Entry e : shown) kb.add(List.of(btn(buttonLabel(e), "e:" + e.getId())));
        addPager(kb, p, "st:" + code(paid) + ":");
        addPendingButtons(kb, pending, "u");
        kb.add(footer(paid, btn("👥 查成員項目", "mem:0")));
        return Reply.htmlWithButtons(Reply.page("E2") + cards("📅 <b>" + formatMonth(now.atDay(1)) + "</b>"
                + (overdue > 0 ? "（含之前月份未轉帳 " + overdue + " 筆）" : "") + "\n"
                + listHeader(paid, items), shown, pending, true), kb);
    }

    public Reply members(long chatId, int page) {
        List<LedgerService.OwnerTotal> rows = ledger.summary(chatId);
        if (rows.isEmpty()) {
            return Reply.withButtons(Reply.page("E4") + "📭 這個群組還沒有任何項目", List.of(List.of(home())));
        }
        Page p = Page.of(rows.size(), page);
        List<List<Button>> kb = new ArrayList<>();
        for (LedgerService.OwnerTotal r : rows.subList(p.from, p.to)) {
            kb.add(List.of(btn(ledger.memberLabel(chatId, r.ownerId())
                            + "　" + UNPAID + " " + Amounts.format(r.unpaid()) + "｜" + PAID + " " + Amounts.format(r.paid()),
                    "l:" + r.ownerId() + ":u:0")));
        }
        addPager(kb, p, "mem:");
        kb.add(List.of(home()));
        return Reply.withButtons(Reply.page("E4") + "👥 要查看誰的項目？", kb);
    }

    /** 某人某種轉帳狀態的項目。 */
    public Reply ownerList(long chatId, long ownerId, long viewerId, boolean paid, int page) {
        String who = ledger.memberLabel(chatId, ownerId);
        List<Entry> all = ledger.list(chatId, ownerId);
        List<Entry> items = all.stream().filter(e -> e.isPaid() == paid).toList();
        List<Statement> pending = paid ? List.of() : bank.pendingStatements(chatId, ownerId, viewerId);
        List<List<Button>> kb = new ArrayList<>();
        kb.add(tabs(paid, items.size(), all.size() - items.size(), "l:" + ownerId + ":"));

        if (items.isEmpty() && pending.isEmpty()) {
            kb.add(paid ? List.of(btn("➕ 記一筆", "ask:add"), home())
                    : List.of(btn("➕ 記一筆", "ask:add"), btn("💳 信用卡", "bk"), home()));
            return Reply.withButtons(Reply.page("E3") + "📭 " + who + " 沒有" + statusName(paid) + "的項目", kb);
        }
        items = items.stream().sorted(BY_DUE).toList();
        Page p = Page.of(items.size(), page);
        List<Entry> shown = items.subList(p.from, p.to);
        for (Entry e : shown) kb.add(List.of(btn(buttonLabel(e), "e:" + e.getId())));
        addPager(kb, p, "l:" + ownerId + ":" + code(paid) + ":");
        addPendingButtons(kb, pending, "l");
        kb.add(footer(paid, btn("👥 成員", "mem:0")));
        return Reply.htmlWithButtons(Reply.page("E3") + cards("📋 <b>" + Reply.escape(who) + "</b>\n" + listHeader(paid, items), shown, pending, false), kb);
    }

    public Reply entryDetail(long chatId, long entryId) {
        return entryDetail(ledger.find(chatId, entryId));
    }

    public Reply entryDetail(Entry e) {
        return Reply.withButtons(Reply.page("C1") + "🧾 #" + e.getId() + "\n" + block(e), entryKeyboard(e));
    }

    /** 編輯畫面（群組成員都能打開）。 */
    public Reply editDetail(Entry e) {
        return Reply.withButtons(Reply.page("C2") + "✏️ 編輯 #" + e.getId() + "\n" + block(e), editKeyboard(e));
    }

    /** 項目詳情的按鈕（精簡）：轉帳狀態、帳單明細、編輯、返回、首頁。 */
    public List<List<Button>> entryKeyboard(Entry e) {
        long id = e.getId();
        Button payToggle = e.isPaid()
                ? btn("↩️ 改回未轉帳 " + UNPAID, "pay:" + id + ":0")
                : btn("標記已轉帳 " + PAID, "pay:" + id + ":1");
        List<List<Button>> kb = new ArrayList<>();
        kb.add(List.of(payToggle));
        List<Button> row = new ArrayList<>();
        if (e.getCardId() != null && e.getBillingMonth() != null) {
            // 信用卡自動產生的帳單：可以回去看該期明細
            row.add(btn("💳 帳單明細", "bc:" + e.getCardId() + ":" + e.getBillingMonth().format(DateTimeFormatter.ofPattern("yyyyMM"))));
        }
        row.add(btn("✏️ 編輯", "ed:" + id));
        kb.add(row);
        kb.add(List.of(btn("⬅️ 返回清單", "l:" + e.getOwnerId() + ":" + code(e.isPaid()) + ":0"), home()));
        return kb;
    }

    /** 編輯畫面的按鈕：快速增減、自訂增減、設定金額、修改紀錄、刪除。 */
    public List<List<Button>> editKeyboard(Entry e) {
        long id = e.getId();
        List<Button> plus = new ArrayList<>();
        List<Button> minus = new ArrayList<>();
        for (int step : QUICK_STEPS) {
            plus.add(btn("+" + step, "a:" + id + ":+" + step));
            minus.add(btn("-" + step, "a:" + id + ":-" + step));
        }
        return List.of(
                plus,
                minus,
                List.of(btn("✏️ 自訂增減", "ask:adj:" + id), btn("🟰 設定金額", "ask:set:" + id)),
                List.of(btn("🕘 修改紀錄", "h:" + id), btn("🗑 刪除", "d:" + id)),
                List.of(btn("✅ 完成", "e:" + id), home()));
    }

    public Reply history(long chatId, long entryId) {
        StringBuilder sb = new StringBuilder("🕘 #" + entryId + " 修改紀錄\n");
        for (EntryChange c : ledger.history(chatId, entryId)) {
            sb.append(timeFormat.format(c.getChangedAt())).append("　")
                    .append(ledger.memberLabel(chatId, c.getChangedBy())).append("　")
                    .append(describe(c)).append("\n");
        }
        return Reply.withButtons(Reply.page("C3") + sb.toString().trim(), List.of(List.of(btn("⬅️ 返回 #" + entryId, "e:" + entryId))));
    }

    public Reply deleteConfirm(long chatId, long entryId) {
        Entry e = ledger.find(chatId, entryId);
        return Reply.withButtons(Reply.page("C4") + "確定要刪除這筆嗎？\n" + block(e),
                List.of(List.of(btn("🗑 確定刪除", "dc:" + entryId), btn("取消", "ed:" + entryId))));
    }

    public Reply deleted(Entry e) {
        return Reply.withButtons(Reply.page("C5") + "🗑️ 已刪除 #" + e.getId() + "\n" + block(e),
                List.of(List.of(btn("📋 返回清單", "l:" + e.getOwnerId() + ":" + code(e.isPaid()) + ":0"), home())));
    }

    /** A5 總覽（原 E5 群組合計）：每個人的未轉帳 / 已轉帳，加上清單與其他功能入口。 */
    public Reply overview(long chatId, long viewerId) {
        List<LedgerService.OwnerTotal> rows = ledger.summary(chatId);
        StringBuilder sb = new StringBuilder("📊 <b>總覽</b>（" + UNPAID + " 未轉帳｜" + PAID + " 已轉帳）\n" + SECTION + "\n");
        BigDecimal unpaid = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        if (rows.isEmpty()) sb.append("📭 這個群組還沒有任何項目\n");
        for (LedgerService.OwnerTotal r : rows) {
            sb.append(Reply.escape(ledger.memberLabel(chatId, r.ownerId()))).append("：")
                    .append(UNPAID).append(" <b>").append(Amounts.format(r.unpaid())).append("</b>｜")
                    .append(PAID).append(" <b>").append(Amounts.format(r.paid())).append("</b>\n");
            unpaid = unpaid.add(r.unpaid());
            paid = paid.add(r.paid());
        }
        if (!rows.isEmpty()) {
            sb.append("──────────\n總計：").append(UNPAID).append(" <b>").append(Amounts.format(unpaid)).append("</b>｜")
                    .append(PAID).append(" <b>").append(Amounts.format(paid)).append("</b>");
        }
        // 本月 / 上月：只算帳單月份是那個月的項目
        YearMonth now = YearMonth.now(clock);
        YearMonth prev = now.minusMonths(1);
        List<Entry> unpaidAll = ledger.listByStatus(chatId, false);
        List<Entry> paidAll = ledger.listByStatus(chatId, true);
        sb.append("\n").append(SECTION);
        for (YearMonth m : List.of(now, prev)) {
            List<Entry> u = unpaidAll.stream().filter(e -> monthOf(e).equals(m)).toList();
            List<Entry> d = paidAll.stream().filter(e -> monthOf(e).equals(m)).toList();
            sb.append("\n📅 ").append(m.equals(now) ? "本月" : "上月").append(" ").append(formatMonth(m.atDay(1))).append("：")
                    .append(UNPAID).append(" ").append(u.size()).append(" 筆 <b>").append(Amounts.format(sum(u))).append("</b>｜")
                    .append(PAID).append(" ").append(d.size()).append(" 筆 <b>").append(Amounts.format(sum(d))).append("</b>");
        }
        int unpaidCount = forList(unpaidAll, false, now).size();
        long prevUnpaid = unpaidAll.stream().filter(e -> monthOf(e).equals(prev)).count();
        long nowPaid = paidAll.stream().filter(e -> monthOf(e).equals(now)).count();
        long prevPaid = paidAll.stream().filter(e -> monthOf(e).equals(prev)).count();
        String prevKey = "sm:" + prev.format(YYYYMM) + ":";
        return Reply.htmlWithButtons(Reply.page("A5") + sb.toString().trim(), List.of(
                List.of(btn(UNPAID + " 未轉帳 (" + unpaidCount + ")", "st:u:0"), btn(PAID + " 本月已轉 (" + nowPaid + ")", "st:p:0")),
                List.of(btn(UNPAID + " 上月未轉 (" + prevUnpaid + ")", prevKey + "u:0"), btn(PAID + " 上月已轉 (" + prevPaid + ")", prevKey + "p:0")),
                List.of(btn("📋 我的項目", "me"), btn("👥 查成員項目", "mem:0")),
                List.of(btn("➕ 記一筆", "ask:add"), btn("⚙️ 設定", "cfg")),
                List.of(home())));
    }

    // ---- 需要打字輸入的提示（使用者「回覆」這則訊息來輸入） ----

    public Reply adjustPrompt(long chatId, long entryId, String mention) {
        Entry e = ledger.find(chatId, entryId);
        return Reply.prompt("✏️ #" + entryId + " " + ADJUST_PROMPT + "\n" + mentionPrefix(mention)
                + "目前金額 " + Amounts.format(e.getAmount()) + "，請「回覆這則訊息」輸入 +金額 或 -金額，例：+200", "+200", mention != null);
    }

    public Reply setPrompt(long chatId, long entryId, String mention) {
        Entry e = ledger.find(chatId, entryId);
        return Reply.prompt("🟰 #" + entryId + " " + SET_PROMPT + "\n" + mentionPrefix(mention)
                + "目前金額 " + Amounts.format(e.getAmount()) + "，請「回覆這則訊息」輸入新的金額，例：1500", "1500", mention != null);
    }

    // ---- 小工具 ----

    static Button btn(String text, String data) {
        return new Button(text, data);
    }

    static Button home() {
        return btn("🏠 首頁", "menu");
    }

    static Button view(long entryId) {
        return btn("🧾 查看 #" + entryId, "e:" + entryId);
    }

    /** 清單最下面一列；未轉帳清單多一顆「💳 信用卡」（設定信用卡、新增卡片的入口）。 */
    private static List<Button> footer(boolean paid, Button members) {
        return paid ? List.of(members, home()) : List.of(members, btn("💳 信用卡", "bk"), home());
    }

    /** 未轉帳 / 已轉帳 切換分頁，目前所在的那個前面加 ▶。 */
    private static List<Button> tabs(boolean paid, int currentCount, int otherCount, String prefix) {
        int unpaidCount = paid ? otherCount : currentCount;
        int paidCount = paid ? currentCount : otherCount;
        return List.of(
                btn((paid ? "" : "▶ ") + UNPAID + " 未轉帳 (" + unpaidCount + ")", prefix + "u:0"),
                btn((paid ? "▶ " : "") + PAID + " 已轉帳 (" + paidCount + ")", prefix + "p:0"));
    }

    private String buttonLabel(Entry e) {
        String label = (overdue(e) ? "⚠️ " : "") + noteOf(e) + "　" + Amounts.format(e.getAmount());
        return label.length() > 40 ? label.substring(0, 40) + "…" : label;
    }

    private static String noteOf(Entry e) {
        return e.getNote() == null || e.getNote().isBlank() ? "-" : e.getNote();
    }

    private static String mentionPrefix(String mention) {
        return mention == null ? "" : mention + " ";
    }

    private static BigDecimal sum(List<Entry> items) {
        return items.stream().map(Entry::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    String describe(EntryChange c) {
        return switch (c.getType()) {
            case CREATE -> "新增 " + Amounts.format(c.getAfter());
            case DELETE -> "刪除（原為 " + Amounts.format(c.getBefore()) + "）";
            case PAID -> "標記已轉帳 " + PAID;
            case UNPAID -> "改回未轉帳 " + UNPAID;
            default -> Amounts.format(c.getBefore()) + " → " + Amounts.format(c.getAfter());
        };
    }

    private static void addPager(List<List<Button>> kb, Page p, String prefix) {
        if (p.pages <= 1) return;
        List<Button> row = new ArrayList<>();
        if (p.page > 0) row.add(btn("◀️ 上一頁", prefix + (p.page - 1)));
        row.add(btn((p.page + 1) + " / " + p.pages, "noop"));
        if (p.page < p.pages - 1) row.add(btn("下一頁 ▶️", prefix + (p.page + 1)));
        kb.add(row);
    }

    private record Page(int page, int pages, int from, int to) {
        static Page of(int size, int requested) {
            int pages = Math.max(1, (size + PAGE_SIZE - 1) / PAGE_SIZE);
            int page = Math.min(Math.max(0, requested), pages - 1);
            int from = page * PAGE_SIZE;
            return new Page(page, pages, from, Math.min(size, from + PAGE_SIZE));
        }
    }
}
