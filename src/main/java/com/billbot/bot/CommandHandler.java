package com.billbot.bot;

import com.billbot.domain.Entry;
import com.billbot.service.Adjustment;
import com.billbot.service.Amounts;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import com.billbot.service.RecurringService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.billbot.bot.Views.btn;
import static com.billbot.bot.Views.home;
import static com.billbot.bot.Views.view;

/**
 * 處理文字訊息：斜線指令，以及使用者「回覆」bot 輸入提示的內容。
 * 大部分操作建議用 /menu 的按鈕，指令保留給習慣打字的人。
 */
@Component
public class CommandHandler {

    static final String HELP = """
            📒 記帳 bot
            輸入 /menu 開啟按鈕選單，用按鈕就能記帳、查詢、增減金額。

            也可以直接打指令：
            /add — 新增單筆支付（月份 → 項目 → 金額 → 繳費期限），例：房租、房貸
            /add 金額 [項目] — 快速新增（本月、不設期限），例：/add 1000 午餐
            /list [@某人] — 列出未轉帳項目（不填就是自己；也可以回覆某人的訊息再打 /list）
            /total [@某人] — 未轉帳 / 已轉帳合計
            /all — 總覽（群組每個人的合計）
            /edit 編號 +金額 / -金額 / =金額 — 例：/edit 12 +200
            /paid 編號 — 標記已轉帳 ✅
            /unpaid 編號 — 改回未轉帳 ❌
            /del 編號 — 刪除
            /history 編號 — 查看修改紀錄
            /fixed — 🔁 週期性支出（房租、房貸…每月自動產生未轉帳項目）
            /card — ⚙️ 設定信用卡的結帳日與繳費期限（分期、當月消費、出帳在首頁點卡片）
            """;

    private static final Pattern ADJUST_PROMPT = Pattern.compile("^✏️ #(\\d+) " + Views.ADJUST_PROMPT);
    private static final Pattern SET_PROMPT = Pattern.compile("^🟰 #(\\d+) " + Views.SET_PROMPT);

    private final LedgerService ledger;
    private final Views views;
    private final AddWizard wizard;
    private final BankHandler bank;
    private final RecurringHandler recurring;
    private final RecurringService recurrings;
    private final Clock clock;

    public CommandHandler(LedgerService ledger, Views views, AddWizard wizard, BankHandler bank,
                          RecurringHandler recurring, RecurringService recurrings, Clock clock) {
        this.recurring = recurring;
        this.recurrings = recurrings;
        this.ledger = ledger;
        this.views = views;
        this.wizard = wizard;
        this.bank = bank;
        this.clock = clock;
    }

    /** 回傳要回覆的訊息；不是給 bot 的訊息就回傳 empty。 */
    public Optional<Reply> handle(IncomingMessage msg) {
        return process(msg).map(MessageOutcome::reply);
    }

    /** 與 {@link #handle} 相同，另外可能要求改寫先前的訊息。 */
    public Optional<MessageOutcome> process(IncomingMessage msg) {
        if (msg.text() == null) return Optional.empty();

        ledger.touchMember(msg.chatId(), msg.fromId(), msg.fromUsername(), msg.fromName());
        if (msg.replyToUserId() != null && !msg.replyToIsBot()) {
            ledger.touchMember(msg.chatId(), msg.replyToUserId(), msg.replyToUsername(), msg.replyToName());
        }

        String text = msg.text().trim();
        try {
            if (text.startsWith("/") || msg.replyToBotText() != null) recurrings.ensure(msg.chatId()); // 週期性支出補產生到下個月
            if (!text.startsWith("/")) {
                if (msg.replyToBotText() == null) return Optional.empty();
                Optional<MessageOutcome> wizardAnswer = wizard.answer(msg, msg.replyToBotText());
                if (wizardAnswer.isPresent()) return wizardAnswer;
                Optional<Reply> bankAnswer = bank.answer(msg, msg.replyToBotText());
                if (bankAnswer.isPresent()) return bankAnswer.map(MessageOutcome::of);
                Optional<Reply> recurringAnswer = recurring.answer(msg, msg.replyToBotText());
                if (recurringAnswer.isPresent()) return recurringAnswer.map(MessageOutcome::of);
                return Optional.ofNullable(answerPrompt(msg, text)).map(MessageOutcome::of);
            }

            String[] parts = text.split("\\s+", 2);
            // 群組中指令會長這樣：/add@MyBillBot 1000
            String command = parts[0].substring(1).split("@", 2)[0].toLowerCase();
            String args = parts.length > 1 ? parts[1].trim() : "";

            return Optional.ofNullable(switch (command) {
                case "add" -> args.isEmpty() ? wizard.start(msg.chatId(), msg.fromId()) : add(msg, args);
                case "start", "menu" -> views.menu(msg.chatId(), msg.fromId());
                case "help" -> Reply.withButtons(Reply.page("E7") + HELP, List.of(List.of(home())));
                case "list" -> views.ownerList(msg.chatId(), resolveTarget(msg, args), msg.fromId(), false, 0);
                case "total" -> total(msg, args);
                case "all" -> views.overview(msg.chatId(), msg.fromId());
                case "card", "bank" -> bank.cards(msg.chatId(), null);
                case "fixed", "recurring" -> recurring.list(msg.chatId(), null);
                case "edit" -> edit(msg, args);
                case "paid" -> paid(msg, requireId(args, "/paid 編號"), true);
                case "unpaid" -> paid(msg, requireId(args, "/unpaid 編號"), false);
                case "del", "delete" -> views.deleted(ledger.delete(msg.chatId(), requireId(args, "/del 編號"), msg.fromId()));
                case "history" -> views.history(msg.chatId(), requireId(args, "/history 編號"));
                default -> null; // 不認識的指令不回應，避免跟群組其他 bot 打架
            }).map(MessageOutcome::of);
        } catch (BotException e) {
            return Optional.of(MessageOutcome.of(Reply.text("⚠️ " + e.getMessage())));
        }
    }

    /** 使用者回覆了 bot 的輸入提示（按鈕「記一筆」「自訂增減」「設定金額」送出的訊息）。 */
    private Reply answerPrompt(IncomingMessage msg, String input) {
        String prompt = msg.replyToBotText();
        if (prompt.startsWith(Views.ADD_PROMPT)) return add(msg, input);

        Matcher m = ADJUST_PROMPT.matcher(prompt);
        if (m.find()) {
            if (!input.startsWith("+") && !input.startsWith("-")) {
                throw new BotException("請輸入 +金額 或 -金額，例：+200 或 -100");
            }
            return adjusted(msg, Long.parseLong(m.group(1)), Adjustment.parse(input));
        }
        m = SET_PROMPT.matcher(prompt);
        if (m.find()) {
            return adjusted(msg, Long.parseLong(m.group(1)), Adjustment.parse("=" + input.replaceFirst("^=", "")));
        }
        return null; // 回覆的是 bot 的其他訊息，不處理
    }

    /** 打字快速記帳：/add 金額 [項目]，月份為本月、不設繳費期限。 */
    private Reply add(IncomingMessage msg, String args) {
        String[] p = args.split("\\s+", 2);
        BigDecimal amount = Amounts.parsePositive(p[0]);
        String note = p.length > 1 ? truncate(p[1].trim(), 200) : null;
        Entry e = ledger.add(msg.chatId(), msg.fromId(), amount, note, msg.fromId(), LocalDate.now(clock), null);
        return views.added(e);
    }

    private Reply total(IncomingMessage msg, String args) {
        long owner = resolveTarget(msg, args);
        return Reply.withButtons(Reply.page("E6") + "💰 " + ledger.memberLabel(msg.chatId(), owner) + " 合計\n"
                        + "❌ 未轉帳：" + Amounts.format(ledger.total(msg.chatId(), owner, false)) + "\n"
                        + "✅ 已轉帳：" + Amounts.format(ledger.total(msg.chatId(), owner, true)),
                List.of(List.of(btn("❌ 未轉帳項目", "l:" + owner + ":u:0"), btn("✅ 已轉帳項目", "l:" + owner + ":p:0")),
                        List.of(home())));
    }

    private Reply paid(IncomingMessage msg, long id, boolean paid) {
        Entry e = ledger.setPaid(msg.chatId(), id, paid, msg.fromId());
        String head = (paid ? "✅ 已標記為已轉帳" : "❌ 已改回未轉帳") + " #" + id
                + "\n修改者：" + ledger.memberLabel(msg.chatId(), msg.fromId());
        return Reply.withButtons(Reply.page("B6") + head + "\n\n" + views.block(e), views.entryKeyboard(e));
    }

    private Reply edit(IncomingMessage msg, String args) {
        String[] p = args.split("\\s+", 2);
        if (p.length < 2) throw new BotException("用法：/edit 編號 +金額 | -金額 | =金額，例：/edit 12 +200");
        return adjusted(msg, parseId(p[0]), Adjustment.parse(p[1]));
    }

    /** 套用調整，回覆結果並附上該項目的操作按鈕，方便繼續調整。 */
    private Reply adjusted(IncomingMessage msg, long id, Adjustment adj) {
        LedgerService.AdjustResult r = ledger.adjust(msg.chatId(), id, adj, msg.fromId());
        String head = "✏️ 已修改 #" + id + "：" + Amounts.format(r.before()) + " → " + Amounts.format(r.after())
                + "\n修改者：" + ledger.memberLabel(msg.chatId(), msg.fromId());
        return Reply.withButtons(Reply.page("C2") + head + "\n\n" + views.block(r.entry()), views.editKeyboard(r.entry()));
    }

    /** 決定要查誰：有 @username 就用它，否則看是否回覆別人的訊息，都沒有就是自己。 */
    private long resolveTarget(IncomingMessage msg, String args) {
        String first = args.isEmpty() ? "" : args.split("\\s+")[0];
        if (first.startsWith("@")) {
            return ledger.findMemberByUsername(msg.chatId(), first)
                    .orElseThrow(() -> new BotException("找不到 " + first
                            + "。對方需要先在群組裡發過言（bot 才認得），或改用 /menu →「查成員項目」"))
                    .getUserId();
        }
        if (msg.replyToUserId() != null && !msg.replyToIsBot()) return msg.replyToUserId();
        return msg.fromId();
    }

    private static long requireId(String args, String usage) {
        if (args.isEmpty()) throw new BotException("用法：" + usage);
        return parseId(args.split("\\s+")[0]);
    }

    private static long parseId(String s) {
        String v = s.startsWith("#") ? s.substring(1) : s;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new BotException("編號格式不正確：「" + s + "」，例如 12 或 #12");
        }
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
