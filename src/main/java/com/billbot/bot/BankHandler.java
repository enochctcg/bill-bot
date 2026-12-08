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
 * 「💳 信用卡帳單」：設定信用卡（結帳日、繳費期限），記錄分期與每期新增消費。
 *
 * <p>按鈕 callback data：
 * <pre>
 * bk                       信用卡列表：自己的卡 + 其他成員公開的卡
 * bc:{cardId}[:{yyyyMM}]   某張卡某期帳單（不填月份 = 目前這期）
 * bg:{cardId}:{yyyyMM}[:{u|l}]  產生 / 更新該期帳單；u / l 表示從群組 / 個人未轉帳清單按的，產生後回到清單
 * bi:{itemId}:{yyyyMM}     刪除分期 / 消費的確認；bix:... 確定刪除
 * bd:{cardId}              刪除信用卡的確認；bdx:{cardId} 確定刪除
 * bv:{cardId}:{1|0}[:k]   設為公開 / 不公開（不公開時其他成員看不到明細與提醒）；k = 從列表按的，回到列表
 * ba                       新增信用卡：選銀行
 * bb:{owner}:{key}         選結帳日（key = i{預設銀行序號} 或 c{自行輸入的名稱}）
 * bsd:{owner}:{key}:{結帳日}          選繳費期限
 * bdd:{owner}:{key}:{結帳日}:{期限}    建立信用卡
 * bcd:{cardId}             修改日期：選結帳日；bce:{cardId}:{結帳日} 選繳費期限；bcf:{cardId}:{結帳日}:{期限} 儲存
 * ask:card                 新增信用卡：自行輸入銀行名稱（打字回覆）
 * ask:inst:{cardId}:{yyyyMM} / ask:chg:{cardId}:{yyyyMM}   新增分期 / 新增消費（打字回覆）
 * </pre>
 */
@Component
public class BankHandler {

    static final String CARD_PROMPT = "💳 新增信用卡";
    private static final Pattern INST_PROMPT = Pattern.compile("^💳 #(\\d+) (\\d{4})/(\\d{2}) 新增分期");
    private static final Pattern CHARGE_PROMPT = Pattern.compile("^💳 #(\\d+) (\\d{4})/(\\d{2}) (新增消費|記總帳)");
    private static final Pattern INTEGER = Pattern.compile("\\d{1,3}");

    /** 新增信用卡時的預設銀行按鈕。 */
    static final List<String> BANKS = List.of(
            "中信", "國泰世華", "台新", "玉山", "富邦", "永豐",
            "聯邦", "星展", "第一", "兆豐", "華南", "合庫");
    /** 自行輸入的名稱會放進按鈕資料，限制長度以符合 Telegram 64 bytes 上限。 */
    static final int MAX_CUSTOM_NAME = 10;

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
                BankCard c = bank.viewable(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit(statement(c, p.length > 2 ? month(p[2]) : openMonth(c), null));
            }
            case "bg" -> {
                YearMonth m = month(p, 2);
                BillResult r = bank.generateBill(chat, num(p, 1), ev.fromId(), m);
                BankCard c = bank.card(chat, num(p, 1));
                String back = p.length > 3 ? p[3] : "";
                // 從未轉帳清單按的，產生後回到清單，就能看到這筆帳單
                if (back.equals("u")) yield CallbackResult.edit(billToast(r), views.statusList(chat, ev.fromId(), false, 0));
                if (back.equals("m")) yield CallbackResult.edit(billToast(r), views.monthView(chat, ev.fromId(), m));
                if (back.equals("l")) yield CallbackResult.edit(billToast(r), views.ownerList(chat, c.getOwnerId(), ev.fromId(), false, 0));
                yield CallbackResult.edit(billToast(r), statement(c, m, r.entry() == null ? null : addedHead(r.entry())));
            }
            case "bi" -> CallbackResult.edit(itemConfirm(chat, num(p, 1), month(p, 2), ev.fromId()));
            case "bix" -> {
                CardItem item = bank.deleteItem(chat, num(p, 1), ev.fromId());
                BankCard c = bank.card(chat, item.getCardId());
                yield CallbackResult.edit("已刪除", statement(c, month(p, 2), "🗑 已刪除：" + itemLabel(item, month(p, 2))));
            }
            case "bv" -> {
                boolean pub = num(p, 2) == 1;
                BankCard c = bank.setPublic(chat, num(p, 1), ev.fromId(), pub);
                String toast = (pub ? "🔓 " : "🔒 ") + c.getName() + (pub ? " 已設為公開" : " 已設為不公開");
                // 從信用卡列表按的就回到列表
                if (p.length > 3 && p[3].equals("k")) yield CallbackResult.edit(toast, cards(chat, ev.fromId()));
                yield CallbackResult.edit(toast, statement(c, openMonth(c),
                        pub ? "🔓 已設為公開：群組成員可以查看這張卡的明細"
                                : "🔒 已設為不公開：只有你可以查看這張卡的明細與提醒"));
            }
            case "bd" -> {
                BankCard c = bank.ownedCard(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit(Reply.withButtons("確定要刪除信用卡「" + c.getName() + "」嗎？\n"
                                + "已產生的帳單會保留在清單裡，分期與消費紀錄不再顯示。",
                        List.of(List.of(btn("🗑 確定刪除", "bdx:" + c.getId()), btn("取消", "bc:" + c.getId())))));
            }
            case "bdx" -> {
                BankCard c = bank.deleteCard(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit("已刪除", Reply.withButtons("🗑 已刪除信用卡「" + c.getName() + "」",
                        List.of(List.of(btn("💳 信用卡列表", "bk"), home()))));
            }
            case "ba" -> CallbackResult.edit(bankPicker(chat, ev.fromId()));
            case "bb" -> {
                long owner = flowOwner(ev, p);
                String key = key(p, 2);
                nameOf(key); // 檢查格式
                yield CallbackResult.edit(statementDayPicker(owner, key));
            }
            case "bsd" -> {
                long owner = flowOwner(ev, p);
                yield CallbackResult.edit(dueDayPicker(owner, key(p, 2), day(p, 3)));
            }
            case "bdd" -> {
                long owner = flowOwner(ev, p);
                BankCard c = bank.addCard(chat, owner, nameOf(key(p, 2)), day(p, 3), day(p, 4));
                yield CallbackResult.edit("已新增", statement(c, openMonth(c), "✅ 已新增信用卡「" + c.getName() + "」"));
            }
            case "bcd" -> {
                BankCard c = bank.ownedCard(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit(Reply.withButtons(editHeader(c) + "① 請選擇新的結帳日（每月幾號）",
                        dayGrid("bce:" + c.getId() + ":", 0, c.getStatementDay(),
                                List.of(btn("✖️ 取消", "bc:" + c.getId())))));
            }
            case "bce" -> {
                BankCard c = bank.ownedCard(chat, num(p, 1), ev.fromId());
                int sd = day(p, 2);
                yield CallbackResult.edit(Reply.withButtons(editHeader(c) + "✔ 結帳日：每月 " + sd + " 號\n"
                                + "② 請選擇新的繳費期限（每月幾號）\n比結帳日早的日期，會算在結帳的下個月",
                        dayGrid("bcf:" + c.getId() + ":" + sd + ":", sd, c.getDueDay(),
                                List.of(btn("⬅️ 上一步", "bcd:" + c.getId()), btn("✖️ 取消", "bc:" + c.getId())))));
            }
            case "bcf" -> {
                BankCard c = bank.setDays(chat, num(p, 1), ev.fromId(), day(p, 2), day(p, 3));
                yield CallbackResult.edit("已儲存", statement(c, openMonth(c), "✅ 已改為" + daysText(c)
                        + "（已產生的帳單期限不會變）"));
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
                    + "請「回覆這則訊息」輸入銀行名稱（" + MAX_CUSTOM_NAME + " 字以內），例：渣打", "渣打", selective);
            case "inst" -> {
                BankCard c = bank.ownedCard(ev.chatId(), num(p, 2), ev.fromId());
                String m = MONTH.format(month(p, 3));
                yield Reply.prompt("💳 #" + c.getId() + " " + m + " 新增分期\n" + who
                        + c.getName() + "：請「回覆這則訊息」輸入：項目 每期金額 總期數 目前第幾期\n"
                        + "例：iPhone 2000 12 3（" + m + " 帳單是第 3 期）", "iPhone 2000 12 3", selective);
            }
            case "chg" -> {
                BankCard c = bank.ownedCard(ev.chatId(), num(p, 2), ev.fromId());
                String m = MONTH.format(month(p, 3));
                yield Reply.prompt("💳 #" + c.getId() + " " + m + " 記總帳\n" + who
                        + c.getName() + " " + m + " 帳單：請「回覆這則訊息」輸入本期總帳金額（可加說明）\n"
                        + "例：32000 或 32000 帳單總額", "32000", selective);
            }
            default -> throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        };
    }

    // ---- 打字回覆 ----

    /** 若是回覆信用卡的提示就處理，否則 empty。 */
    public Optional<Reply> answer(IncomingMessage msg, String promptText) {
        String input = msg.text().trim();
        long chat = msg.chatId();
        long user = msg.fromId();

        if (promptText.startsWith(CARD_PROMPT) || promptText.startsWith("💳 新增銀行卡")) { // 舊提示也接受
            // 也接受一次打完：名稱 結帳日 繳費期限
            String[] t = input.split("\\s+");
            if (t.length >= 3 && INTEGER.matcher(t[t.length - 1]).matches() && INTEGER.matcher(t[t.length - 2]).matches()) {
                BankCard c = bank.addCard(chat, user, join(t, 0, t.length - 2),
                        integer(t[t.length - 2], "結帳日"), integer(t[t.length - 1], "繳費期限"));
                return Optional.of(statement(c, openMonth(c), "✅ 已新增信用卡「" + c.getName() + "」"));
            }
            String name = input.replace(":", "").trim();
            if (name.isEmpty()) throw new BotException("請輸入銀行名稱，例：渣打");
            if (name.length() > MAX_CUSTOM_NAME) throw new BotException("銀行名稱請在 " + MAX_CUSTOM_NAME + " 個字以內");
            checkNotOwned(chat, user, name);
            return Optional.of(statementDayPicker(user, "c" + name));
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
            return Optional.of(statement(c, month, "✅ 已記總帳：" + itemLabel(item, month)));
        }
        return Optional.empty();
    }

    // ---- 畫面 ----

    /** 某人的信用卡列表。 */
    /**
     * 群組的信用卡列表：自己的卡（含不公開）+ 其他成員公開的卡。
     * 每張卡一顆按鈕「PSE Enoch 中信 2026/12 帳單 0 有分期」；自己的卡在下方有公開 / 不公開切換。
     */
    public Reply cards(long chatId, long viewerId) {
        List<BankCard> cards = bank.visibleCards(chatId, viewerId);
        List<List<Button>> kb = new ArrayList<>();
        StringBuilder sb = new StringBuilder("💳 信用卡\n");
        if (cards.isEmpty()) {
            sb.append("\n還沒有設定信用卡，按「➕ 新增信用卡」開始。\n設定好結帳日與繳費期限後，就能記錄每期總帳與分期，結帳後自動產生帳單。");
        }
        boolean hasMine = false;
        for (BankCard c : cards) {
            String owner = ledger.memberLabel(chatId, c.getOwnerId());
            sb.append("\n• ").append(Reply.escape(owner)).append(" <b>").append(Reply.escape(c.getName())).append("</b>｜")
                    .append(daysText(c));
            // 帳單按鈕後面接鎖頭：自己的卡按鎖頭切換公開 / 不公開
            Button bill = btn(cardLabel(c, owner), "bc:" + c.getId());
            if (c.getOwnerId() == viewerId) {
                hasMine = true;
                kb.add(List.of(bill, c.isPublicCard()
                        ? btn("🔓", "bv:" + c.getId() + ":0:k")
                        : btn("🔒", "bv:" + c.getId() + ":1:k")));
            } else {
                kb.add(List.of(bill));
            }
        }
        if (hasMine) sb.append("\n\n🔓 公開・🔒 不公開，按鎖頭切換");
        kb.add(List.of(btn("➕ 新增信用卡", "ba")));
        kb.add(List.of(home()));
        return Reply.htmlWithButtons(sb.toString(), kb);
    }

    /** PSE Enoch 中信 2026/12 帳單 0 有分期 */
    private String cardLabel(BankCard c, String owner) {
        YearMonth open = openMonth(c);
        Statement s = bank.statement(c, open);
        return owner + " " + c.getName() + " " + MONTH.format(open) + " 帳單 " + Amounts.format(s.total())
                + (s.installments().isEmpty() ? "" : " 有分期");
    }

    /** 某張卡某期帳單的明細。 */
    public Reply statement(BankCard c, YearMonth month, String head) {
        Statement s = bank.statement(c, month);
        String ym = YYYYMM.format(month);
        StringBuilder sb = new StringBuilder();
        if (head != null) sb.append(Reply.escape(head)).append("\n\n");
        sb.append("💳 <b>").append(Reply.escape(c.getName())).append("</b>｜").append(MONTH.format(month)).append(" 帳單 ")
                .append(c.isPublicCard() ? "🔓" : "🔒").append("\n")
                .append("出帳 ").append(views.shortDate(c.statementDate(month)))
                .append("・繳費期限 ").append(views.shortDate(c.dueDate(month))).append("\n")
                .append("狀態：").append(status(s)).append("\n");

        if (!s.hasCharges()) {
            sb.append("\n🧾 本期總帳：尚未記錄\n");
        } else {
            sb.append("\n🧾 本期總帳\n");
            for (CardItem i : s.charges()) sb.append("• ").append(itemHtml(i, month)).append("\n");
            sb.append("──────────\n合計：<b>").append(Amounts.format(s.total())).append("</b>\n");
        }
        if (!s.installments().isEmpty()) {
            sb.append("\n📦 分期\n");
            for (CardItem i : s.installments()) sb.append("• ").append(itemHtml(i, month)).append("\n");
            sb.append("分期小計：<b>").append(Amounts.format(s.installmentTotal())).append("</b>");
        }

        List<List<Button>> kb = new ArrayList<>();
        for (CardItem i : s.installments()) kb.add(List.of(btn("🗑 " + shortLabel(i), "bi:" + i.getId() + ":" + ym)));
        for (CardItem i : s.charges()) kb.add(List.of(btn("🗑 " + shortLabel(i), "bi:" + i.getId() + ":" + ym)));
        kb.add(List.of(btn("➕ 本期總帳", "ask:chg:" + c.getId() + ":" + ym), btn("➕ 分期", "ask:inst:" + c.getId() + ":" + ym)));
        kb.add(List.of(btn("◀️ " + MONTH.format(month.minusMonths(1)), "bc:" + c.getId() + ":" + YYYYMM.format(month.minusMonths(1))),
                btn(MONTH.format(month.plusMonths(1)) + " ▶️", "bc:" + c.getId() + ":" + YYYYMM.format(month.plusMonths(1)))));
        List<Button> billRow = new ArrayList<>();
        if (s.bill().isPresent()) {
            Entry e = s.bill().get();
            if (!e.isPaid() && e.getAmount().compareTo(s.total()) != 0) billRow.add(btn("🔄 更新帳單", "bg:" + c.getId() + ":" + ym));
            billRow.add(btn("🧾 查看帳單", "e:" + e.getId()));
            if (!e.isPaid()) billRow.add(btn(Views.UNPAID + " 未轉帳清單", "l:" + c.getOwnerId() + ":u:0"));
        } else if (s.hasCharges()) {
            billRow.add(btn("🧾 產生帳單", "bg:" + c.getId() + ":" + ym));
        }
        if (!billRow.isEmpty()) kb.add(billRow);
        kb.add(List.of(btn("⚙️ 修改日期", "bcd:" + c.getId()), btn("🗑 刪除此卡", "bd:" + c.getId())));
        kb.add(List.of(btn("⬅️ 信用卡列表", "bk"), home()));
        return Reply.htmlWithButtons(sb.toString().trim(), kb);
    }

    // ---- 新增信用卡（按鈕流程） ----

    /** ① 選銀行：預設銀行按鈕（已經有的不顯示）+ 自行輸入。 */
    Reply bankPicker(long chatId, long ownerId) {
        List<String> owned = bank.cardsOf(chatId, ownerId).stream().map(BankCard::getName).toList();
        List<List<Button>> kb = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (int i = 0; i < BANKS.size(); i++) {
            if (owned.contains(BANKS.get(i))) continue;
            row.add(btn(BANKS.get(i), "bb:" + ownerId + ":i" + i));
            if (row.size() == 3) {
                kb.add(row);
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) kb.add(row);
        kb.add(List.of(btn("✏️ 自行輸入", "ask:card")));
        kb.add(List.of(btn("✖️ 取消", "bk")));
        return Reply.withButtons("💳 新增信用卡（" + ledger.memberLabel(chatId, ownerId) + "）\n① 請選擇銀行：", kb);
    }

    /** ② 選結帳日。 */
    private Reply statementDayPicker(long ownerId, String key) {
        return Reply.withButtons("💳 新增信用卡：" + nameOf(key) + "\n② 請選擇結帳日（每月幾號）",
                dayGrid("bsd:" + ownerId + ":" + key + ":", 0, 0,
                        List.of(btn("⬅️ 上一步", "ba"), btn("✖️ 取消", "bk"))));
    }

    /** ③ 選繳費期限。 */
    private Reply dueDayPicker(long ownerId, String key, int statementDay) {
        return Reply.withButtons("💳 新增信用卡：" + nameOf(key) + "\n"
                        + "✔ 結帳日：每月 " + statementDay + " 號\n"
                        + "③ 請選擇繳費期限（每月幾號）\n比結帳日早的日期，會算在結帳的下個月",
                dayGrid("bdd:" + ownerId + ":" + key + ":" + statementDay + ":", statementDay, 0,
                        List.of(btn("⬅️ 上一步", "bb:" + ownerId + ":" + key), btn("✖️ 取消", "bk"))));
    }

    /**
     * 1~31 號的按鈕，每列 7 個。disabled 那天（結帳日）不能選，selected 那天前面加 ▶。
     */
    private static List<List<Button>> dayGrid(String prefix, int disabled, int selected, List<Button> footer) {
        List<List<Button>> kb = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (int d = 1; d <= 31; d++) {
            if (d == disabled) row.add(btn("·", "noop"));
            else row.add(btn(d == selected ? "▶" + d : String.valueOf(d), prefix + d));
            if (row.size() == 7) {
                kb.add(row);
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) kb.add(row);
        kb.add(footer);
        return kb;
    }

    private static String editHeader(BankCard c) {
        return "⚙️ 修改日期：" + c.getName() + "\n目前" + daysText(c) + "\n";
    }

    /** 按鈕流程只能由發起的人操作。 */
    private long flowOwner(CallbackEvent ev, String[] p) {
        long owner = num(p, 1);
        if (owner != ev.fromId()) {
            throw new BotException("這是 " + ledger.memberLabel(ev.chatId(), owner) + " 的設定流程，要新增請自己按 ➕ 新增信用卡");
        }
        return owner;
    }

    private void checkNotOwned(long chatId, long ownerId, String name) {
        if (bank.cardsOf(chatId, ownerId).stream().anyMatch(c -> c.getName().equals(name))) {
            throw new BotException("你已經有一張叫「" + name + "」的信用卡了");
        }
    }

    private static String nameOf(String key) {
        if (key.startsWith("i")) {
            try {
                return BANKS.get(Integer.parseInt(key.substring(1)));
            } catch (RuntimeException e) {
                throw new BotException("這個按鈕已失效，請重新開啟 /menu");
            }
        }
        if (key.startsWith("c") && key.length() > 1) return key.substring(1);
        throw new BotException("這個按鈕已失效，請重新開啟 /menu");
    }

    private static String key(String[] p, int i) {
        if (p.length <= i) throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        return p[i];
    }

    private static int day(String[] p, int i) {
        long d = num(p, i);
        if (d < 1 || d > 31) throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        return (int) d;
    }

    private Reply itemConfirm(long chatId, long itemId, YearMonth month, long actorId) {
        CardItem i = bank.item(chatId, itemId);
        bank.ownedCard(chatId, i.getCardId(), actorId);
        String what = i.isInstallment()
                ? "分期「" + itemLabel(i, month) + "」？\n整筆分期都會刪除，不影響帳單金額"
                : "總帳「" + itemLabel(i, month) + "」？\n已產生且未轉帳的帳單金額會跟著更新";
        String ym = YYYYMM.format(month);
        return Reply.withButtons("確定要刪除" + what,
                List.of(List.of(btn("🗑 確定刪除", "bix:" + itemId + ":" + ym), btn("取消", "bc:" + i.getCardId() + ":" + ym))));
    }

    private String status(Statement s) {
        if (s.bill().isPresent()) {
            Entry e = s.bill().get();
            String paid = e.isPaid() ? Views.PAID + " 已轉帳" : Views.UNPAID + " 未轉帳";
            String diff = !e.isPaid() && e.getAmount().compareTo(s.total()) != 0
                    ? "・帳單 <b>" + Amounts.format(e.getAmount()) + "</b> 與明細不同" : "";
            return "🧾 已產生帳單・" + paid + diff;
        }
        if (s.closed()) return "📭 已出帳・尚未產生帳單";
        return "⏳ 未出帳";
    }

    private String addedHead(Entry e) {
        return "🧾 已加入未轉帳：" + e.getNote() + " " + Amounts.format(e.getAmount())
                + "・期限 " + views.shortDate(e.getDueDate());
    }

    private static String billToast(BillResult r) {
        if (r.entry() == null) return r.before() == null ? "這期沒有任何項目" : "這期已沒有項目，帳單已刪除";
        if (r.created()) return "已產生帳單 " + Amounts.format(r.entry().getAmount());
        return r.before().compareTo(r.entry().getAmount()) == 0 ? "帳單金額沒有變動"
                : "已更新帳單 " + Amounts.format(r.before()) + " → " + Amounts.format(r.entry().getAmount());
    }

    /** iPhone　2,000・第 3/12 期 / 全聯　3,500（純文字，給提示與確認用） */
    static String itemLabel(CardItem i, YearMonth month) {
        String label = noteOf(i) + "　" + Amounts.format(i.getAmount());
        if (i.isInstallment()) label += "・第 " + i.periodIn(month) + "/" + i.getTotalPeriods() + " 期";
        return label;
    }

    /** 同 {@link #itemLabel}，金額粗體（Telegram HTML）。 */
    static String itemHtml(CardItem i, YearMonth month) {
        String label = Reply.escape(noteOf(i)) + "　<b>" + Amounts.format(i.getAmount()) + "</b>";
        if (i.isInstallment()) label += "・第 " + i.periodIn(month) + "/" + i.getTotalPeriods() + " 期";
        return label;
    }

    private static String noteOf(CardItem i) {
        return i.getNote() == null ? (i.isInstallment() ? "分期" : "總帳") : i.getNote();
    }

    private static String shortLabel(CardItem i) {
        String note = i.getNote() == null ? (i.isInstallment() ? "分期" : "總帳") : i.getNote();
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
