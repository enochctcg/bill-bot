package com.billbot.bot;

import com.billbot.bot.Reply.Button;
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
    static final String UNPAID = "❌";

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");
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

    /** 卡片清單內文（含標題、分頁內的卡片、尚未產生的銀行帳單、提示）。 */
    private String cards(String title, List<Entry> page, List<Statement> pending, boolean withOwner) {
        StringBuilder sb = new StringBuilder(title).append("\n");
        for (Entry e : page) sb.append("\n").append(card(e)).append("\n");
        if (!pending.isEmpty()) {
            sb.append("\n💳 <b>銀行帳單提醒（尚未產生帳單）</b>\n");
            for (Statement s : pending) sb.append(pendingLine(s, withOwner)).append("\n");
            if (pending.stream().anyMatch(Statement::hasCharges)) sb.append("按「🧾 產生」就會加入未轉帳\n");
        }
        return sb.append("\n👇 點選項目可以修改或標記轉帳").toString();
    }

    /**
     * <pre>
     * 　聯邦（2026/12）💰 <b>41,500</b> 元・12/17 結帳      ← 已記總帳
     * 　聯邦（2026/12）未出帳・12/17 結帳                    ← 只有分期
     * 　　📦 Dior包包 14,833（第 2/6 期）
     * </pre>
     */
    private String pendingLine(Statement s, boolean withOwner) {
        String who = withOwner ? Reply.escape(ledger.memberLabel(s.card().getChatId(), s.card().getOwnerId())) + " " : "";
        String when = s.closed() ? "已結帳" : shortDate(s.card().statementDate(s.month())) + " 結帳";
        StringBuilder sb = new StringBuilder("　" + who + Reply.escape(s.card().getName())
                + "（" + formatMonth(s.month().atDay(1)) + "）");
        sb.append(s.hasCharges() ? "💰 <b>" + Amounts.format(s.total()) + "</b> 元・" + when : "未出帳・" + when);
        for (var i : s.installments()) {
            sb.append("\n　　📦 ").append(Reply.escape(i.getNote() == null ? "分期" : i.getNote())).append(" ")
                    .append(Amounts.format(i.getAmount()))
                    .append("（第 ").append(i.periodIn(s.month())).append("/").append(i.getTotalPeriods()).append(" 期）");
        }
        if (s.installments().size() > 1) {
            sb.append("\n　　分期小計 ").append(Amounts.format(s.installmentTotal()));
        }
        return sb.toString();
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
                    : btn("💳 查看 " + name + " 分期", "bc:" + s.card().getId() + ":" + ym)));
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
                + "變更時間：" + timeFormat.format(e.getChangedAt());
    }

    /** 新增成功的畫面。 */
    public Reply added(Entry e) {
        BigDecimal unpaid = ledger.total(e.getChatId(), e.getOwnerId(), false);
        String text = "📝 已記錄 #" + e.getId() + "\n" + block(e)
                + "\n\n" + ledger.memberLabel(e.getChatId(), e.getOwnerId()) + " 未轉帳合計：" + Amounts.format(unpaid);
        return Reply.withButtons(text, List.of(
                List.of(btn("標記已轉帳 " + PAID, "pay:" + e.getId() + ":1"), view(e.getId())),
                List.of(btn("➕ 再記一筆", "ask:add"), btn("📋 我的項目", "me")),
                List.of(home())));
    }

    // ---- 畫面 ----

    public Reply menu() {
        return Reply.withButtons("📒 記帳選單\n請選擇要做的事：", List.of(
                List.of(btn("➕ 記一筆", "ask:add")),
                List.of(btn(UNPAID + " 未轉帳", "st:u:0"), btn(PAID + " 已轉帳", "st:p:0")),
                List.of(btn("📋 我的項目", "me"), btn("👥 查成員項目", "mem:0")),
                List.of(btn("💳 銀行帳單", "bk"), btn("📊 群組合計", "sum"))));
    }

    /** 群組中所有某種轉帳狀態的項目。 */
    public Reply statusList(long chatId, long viewerId, boolean paid, int page) {
        List<Entry> items = ledger.listByStatus(chatId, paid);
        int otherCount = ledger.listByStatus(chatId, !paid).size();
        List<Statement> pending = paid ? List.of() : bank.pendingStatements(chatId, null, viewerId);
        List<List<Button>> kb = new ArrayList<>();
        kb.add(tabs(paid, items.size(), otherCount, "st:"));

        if (items.isEmpty() && pending.isEmpty()) {
            kb.add(List.of(home()));
            return Reply.withButtons(icon(paid) + " 目前沒有" + statusName(paid) + "的項目", kb);
        }
        items = items.stream().sorted(BY_DUE).toList();
        Page p = Page.of(items.size(), page);
        List<Entry> shown = items.subList(p.from, p.to);
        for (Entry e : shown) kb.add(List.of(btn(buttonLabel(e), "e:" + e.getId())));
        addPager(kb, p, "st:" + code(paid) + ":");
        addPendingButtons(kb, pending, "u");
        kb.add(List.of(btn("👥 查成員項目", "mem:0"), home()));
        return Reply.htmlWithButtons(cards(listHeader(paid, items), shown, pending, true), kb);
    }

    public Reply members(long chatId, int page) {
        List<LedgerService.OwnerTotal> rows = ledger.summary(chatId);
        if (rows.isEmpty()) {
            return Reply.withButtons("📭 這個群組還沒有任何項目", List.of(List.of(home())));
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
        return Reply.withButtons("👥 要查看誰的項目？", kb);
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
            kb.add(List.of(btn("➕ 記一筆", "ask:add"), home()));
            return Reply.withButtons("📭 " + who + " 沒有" + statusName(paid) + "的項目", kb);
        }
        items = items.stream().sorted(BY_DUE).toList();
        Page p = Page.of(items.size(), page);
        List<Entry> shown = items.subList(p.from, p.to);
        for (Entry e : shown) kb.add(List.of(btn(buttonLabel(e), "e:" + e.getId())));
        addPager(kb, p, "l:" + ownerId + ":" + code(paid) + ":");
        addPendingButtons(kb, pending, "l");
        kb.add(List.of(btn("👥 成員", "mem:0"), home()));
        return Reply.htmlWithButtons(cards("📋 <b>" + Reply.escape(who) + "</b>\n" + listHeader(paid, items), shown, pending, false), kb);
    }

    public Reply entryDetail(long chatId, long entryId) {
        return entryDetail(ledger.find(chatId, entryId));
    }

    public Reply entryDetail(Entry e) {
        return Reply.withButtons("🧾 #" + e.getId() + "\n" + block(e), entryKeyboard(e));
    }

    /** 編輯畫面（只有本人能打開，見 {@link LedgerService#findEditable}）。 */
    public Reply editDetail(Entry e) {
        return Reply.withButtons("✏️ 編輯 #" + e.getId() + "\n" + block(e), editKeyboard(e));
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
            // 銀行卡自動產生的帳單：可以回去看該期明細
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
        return Reply.withButtons(sb.toString().trim(), List.of(List.of(btn("⬅️ 返回 #" + entryId, "e:" + entryId))));
    }

    public Reply deleteConfirm(long chatId, long entryId) {
        Entry e = ledger.find(chatId, entryId);
        return Reply.withButtons("確定要刪除這筆嗎？\n" + block(e),
                List.of(List.of(btn("🗑 確定刪除", "dc:" + entryId), btn("取消", "ed:" + entryId))));
    }

    public Reply deleted(Entry e) {
        return Reply.withButtons("🗑️ 已刪除 #" + e.getId() + "\n" + block(e),
                List.of(List.of(btn("📋 返回清單", "l:" + e.getOwnerId() + ":" + code(e.isPaid()) + ":0"), home())));
    }

    public Reply summary(long chatId) {
        List<LedgerService.OwnerTotal> rows = ledger.summary(chatId);
        if (rows.isEmpty()) return Reply.withButtons("📭 這個群組還沒有任何項目", List.of(List.of(home())));
        StringBuilder sb = new StringBuilder("📊 群組合計（" + UNPAID + " 未轉帳｜" + PAID + " 已轉帳）\n");
        BigDecimal unpaid = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        for (LedgerService.OwnerTotal r : rows) {
            sb.append(ledger.memberLabel(chatId, r.ownerId())).append("：")
                    .append(UNPAID).append(" ").append(Amounts.format(r.unpaid())).append("｜")
                    .append(PAID).append(" ").append(Amounts.format(r.paid())).append("\n");
            unpaid = unpaid.add(r.unpaid());
            paid = paid.add(r.paid());
        }
        sb.append("總計：").append(UNPAID).append(" ").append(Amounts.format(unpaid))
                .append("｜").append(PAID).append(" ").append(Amounts.format(paid));
        return Reply.withButtons(sb.toString(), List.of(
                List.of(btn(UNPAID + " 未轉帳", "st:u:0"), btn(PAID + " 已轉帳", "st:p:0")),
                List.of(btn("👥 查成員項目", "mem:0"), home())));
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
