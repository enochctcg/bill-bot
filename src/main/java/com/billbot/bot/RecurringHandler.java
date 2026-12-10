package com.billbot.bot;

import com.billbot.bot.Reply.Button;
import com.billbot.domain.Recurring;
import com.billbot.service.Amounts;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import com.billbot.service.RecurringService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.billbot.bot.Views.btn;
import static com.billbot.bot.Views.home;

/**
 * 週期性支出（房租、房貸…）的畫面。callback data：
 *
 * <pre>
 * rc               F1 週期性支出清單
 * rd:{id}          刪除確認；rdx:{id} 確定刪除
 * ask:rec          新增（回覆：項目 金額 每月繳費日）
 * ask:re:{id}      修改（回覆格式同上）
 * </pre>
 */
@Component
public class RecurringHandler {

    public static final String ADD_PROMPT = "🔁 新增週期性支出";
    private static final Pattern EDIT_PROMPT = Pattern.compile("^🔁 週期性支出#(\\d+) 修改");
    private static final String FORMAT = "項目 金額 每月繳費日，例：房租 19000 5";

    private final RecurringService recurring;
    private final LedgerService ledger;

    public RecurringHandler(RecurringService recurring, LedgerService ledger) {
        this.recurring = recurring;
        this.ledger = ledger;
    }

    public CallbackResult handle(CallbackEvent ev, String[] p) {
        long chat = ev.chatId();
        return switch (p[0]) {
            case "rc" -> CallbackResult.edit(list(chat, null));
            case "rd" -> CallbackResult.edit(deleteConfirm(recurring.find(chat, num(p, 1))));
            case "rdx" -> {
                Recurring r = recurring.delete(chat, num(p, 1), ev.fromId());
                yield CallbackResult.edit("已刪除", list(chat, "🗑 已刪除週期性支出「" + r.getNote() + "」"));
            }
            default -> CallbackResult.error("這個按鈕已失效，請重新開啟 /menu");
        };
    }

    /** ask:rec / ask:re:{id}：送出需要打字回覆的提示。 */
    public Reply prompt(CallbackEvent ev, String[] p, String mention) {
        String who = mention == null ? "" : mention + " ";
        boolean selective = mention != null;
        if (p[1].equals("rec")) {
            return Reply.prompt(ADD_PROMPT + "\n" + who + "請「回覆這則訊息」輸入：" + FORMAT
                    + "\n每個月會自動產生一筆未轉帳項目", "房租 19000 5", selective);
        }
        Recurring r = recurring.find(ev.chatId(), num(p, 2));
        String now = r.getNote().replace(" ", "") + " " + plain(r.getAmount()) + " " + r.getDueDay();
        return Reply.prompt("🔁 週期性支出#" + r.getId() + " 修改\n" + who + "「" + r.getNote() + "」目前：" + now
                + "\n請「回覆這則訊息」輸入：" + FORMAT, now, selective);
    }

    /** 若是回覆週期性支出的提示就處理，否則 empty。 */
    public Optional<Reply> answer(IncomingMessage msg, String promptText) {
        boolean add = promptText.startsWith(ADD_PROMPT);
        Matcher m = EDIT_PROMPT.matcher(promptText);
        if (!add && !m.find()) return Optional.empty();

        String[] t = msg.text().trim().split("\\s+");
        if (t.length < 3) throw new BotException("請輸入：" + FORMAT);
        String note = String.join(" ", java.util.Arrays.copyOfRange(t, 0, t.length - 2));
        BigDecimal amount = Amounts.parsePositive(t[t.length - 2]);
        int day;
        try {
            day = Integer.parseInt(t[t.length - 1].replace("號", "").replace("日", ""));
        } catch (NumberFormatException e) {
            throw new BotException("繳費日請輸入數字（1 ~ 31），例：" + FORMAT);
        }
        if (add) {
            Recurring r = recurring.add(msg.chatId(), msg.fromId(), note, amount, day);
            return Optional.of(list(msg.chatId(), "✅ 已新增週期性支出「" + r.getNote() + "」：每月 " + r.getDueDay() + " 號 "
                    + Amounts.format(r.getAmount()) + "，已產生本月與下月的未轉帳項目"));
        }
        Recurring r = recurring.update(msg.chatId(), Long.parseLong(m.group(1)), msg.fromId(), note, amount, day);
        return Optional.of(list(msg.chatId(), "✏️ 已修改週期性支出「" + r.getNote() + "」：每月 " + r.getDueDay() + " 號 "
                + Amounts.format(r.getAmount()) + "（本月起未轉帳的項目已更新）"));
    }

    /** F1 週期性支出清單。 */
    public Reply list(long chatId, String head) {
        List<Recurring> items = recurring.list(chatId);
        StringBuilder sb = new StringBuilder();
        if (head != null) sb.append(Reply.escape(head)).append("\n").append(Views.SECTION).append("\n");
        sb.append("🔁 <b>週期性支出</b>｜每月自動產生未轉帳項目\n").append(Views.SECTION);
        List<List<Button>> kb = new ArrayList<>();
        if (items.isEmpty()) {
            sb.append("\n還沒有週期性支出。\n房租、房貸這類每月固定的支出，設定一次就會每個月自動產生未轉帳項目。");
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Recurring r : items) {
            total = total.add(r.getAmount());
            sb.append("\n• <b>").append(Reply.escape(r.getNote())).append("</b>　<b>").append(Amounts.format(r.getAmount()))
                    .append("</b>・每月 ").append(r.getDueDay()).append(" 號・")
                    .append(Reply.escape(ledger.memberLabel(chatId, r.getOwnerId())));
            kb.add(List.of(btn("✏️ " + r.getNote(), "ask:re:" + r.getId()), btn("🗑 刪除", "rd:" + r.getId())));
        }
        if (items.size() > 1) sb.append("\n\n每月合計 <b>").append(Amounts.format(total)).append("</b>");
        kb.add(List.of(btn("➕ 新增週期性支出", "ask:rec")));
        kb.add(List.of(home()));
        return Reply.htmlWithButtons(Reply.page("F1") + sb, kb);
    }

    private Reply deleteConfirm(Recurring r) {
        return Reply.withButtons(Reply.page("F2") + "確定要刪除週期性支出「" + r.getNote() + "」？\n"
                        + "之後不會再自動產生；下個月還沒轉帳的項目一起刪除，這個月之前的保留。",
                List.of(List.of(btn("🗑 確定刪除", "rdx:" + r.getId()), btn("取消", "rc"))));
    }

    private static String plain(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }

    private static long num(String[] p, int i) {
        try {
            return Long.parseLong(p[i]);
        } catch (RuntimeException e) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
    }
}
