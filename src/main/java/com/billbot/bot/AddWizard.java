package com.billbot.bot;

import com.billbot.bot.Reply.Button;
import com.billbot.domain.Entry;
import com.billbot.domain.EntryDraft;
import com.billbot.domain.EntryDraft.Step;
import com.billbot.domain.EntryDraftRepository;
import com.billbot.service.Amounts;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.billbot.bot.Views.btn;
import static com.billbot.bot.Views.home;

/**
 * 「記一筆」引導流程：月份 → 項目 → 金額 → 繳費期限 → 確認送出。
 *
 * <p>流程狀態存在 entry_draft，按鈕 callback data 為 {@code w:{draftId}:{動作}[:{參數}]}：
 * <pre>
 * m:{yyyyMM}    選月份          y:{yyyy}     月份畫面換年份
 * i:{項目}      選建議的項目    it           改用打字輸入項目
 * k:{鍵}        數字鍵盤（0-9、000、bs 退格、c 清除）
 * kok           金額確定        ka:{金額}    直接用上次的金額
 * kt            改用打字輸入金額
 * dm:{yyyyMM}   日曆換月        d:{yyyyMMdd|none}  選繳費期限 / 不設定
 * go:{步驟}     從確認畫面回去修改某一步
 * back          上一步          ok 確認送出      x 取消      nop 不做事
 * </pre>
 */
@Component
@Transactional
public class AddWizard {

    static final Pattern PROMPT = Pattern.compile("記一筆 #D(\\d+)「(項目|金額)」");
    private static final int MAX_AMOUNT_DIGITS = 10;
    private static final int MAX_ITEM_LENGTH = 50;
    private static final int SUGGESTIONS = 8;
    private static final String[] WEEKDAYS = {"一", "二", "三", "四", "五", "六", "日"};
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter YYYYMMDD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final EntryDraftRepository drafts;
    private final LedgerService ledger;
    private final Views views;
    private final Clock clock;
    private final List<String> defaultItems;

    public AddWizard(EntryDraftRepository drafts, LedgerService ledger, Views views, Clock clock,
                     @Value("${billbot.default-items:房租,水費,電費,瓦斯費,網路費,管理費}") List<String> defaultItems) {
        this.drafts = drafts;
        this.ledger = ledger;
        this.views = views;
        this.clock = clock;
        this.defaultItems = defaultItems;
    }

    /** 開始新的流程，回傳第一步（選月份）的畫面。 */
    public Reply start(long chatId, long userId) {
        drafts.deleteStale(Instant.now(clock).minus(Duration.ofDays(7)));
        EntryDraft d = drafts.save(new EntryDraft(chatId, userId));
        return render(d, null);
    }

    // ---- 按鈕 ----

    public CallbackResult handle(CallbackEvent ev) {
        String[] p = ev.data().split(":", 4);
        if (p.length < 3) return CallbackResult.error("這個按鈕已失效，請重新按 ➕ 記一筆");
        EntryDraft d = load(ev.chatId(), parseLong(p[1]), ev.fromId());
        d.setMessageId(ev.messageId());
        try {
            return apply(d, p[2], p.length > 3 ? p[3] : "", ev);
        } catch (java.time.DateTimeException | IllegalArgumentException e) {
            throw new BotException("這個按鈕已失效，請重新按 ➕ 記一筆");
        }
    }

    private CallbackResult apply(EntryDraft d, String op, String arg, CallbackEvent ev) {
        switch (op) {
            case "nop" -> {
                return new CallbackResult(null, false, null, null);
            }
            case "y" -> {
                return CallbackResult.edit(render(d, Integer.parseInt(arg)));
            }
            case "m" -> {
                d.setBillingMonth(YearMonth.parse(arg, YYYYMM).atDay(1));
                d.setCalendarYearMonth(null);
                advance(d);
            }
            case "i" -> {
                d.setItem(cleanItem(arg));
                advance(d);
            }
            case "it" -> {
                return CallbackResult.send(prompt(d, "項目", "請「回覆這則訊息」輸入項目名稱，例：房租", "房租", ev));
            }
            case "k" -> d.setAmountText(press(d.getAmountText(), arg));
            case "ka" -> {
                d.setAmount(Amounts.parsePositive(arg));
                d.setAmountText(null);
                advance(d);
            }
            case "kok" -> {
                if (d.getAmountText().isEmpty()) return CallbackResult.error("請先輸入金額");
                d.setAmount(Amounts.parsePositive(d.getAmountText()));
                d.setAmountText(null);
                advance(d);
            }
            case "kt" -> {
                return CallbackResult.send(prompt(d, "金額", "請「回覆這則訊息」輸入金額，例：19000", "19000", ev));
            }
            case "dm" -> d.setCalendarYearMonth(YearMonth.parse(arg, YYYYMM).toString());
            case "d" -> {
                d.setDue(arg.equals("none") ? null : LocalDate.parse(arg, YYYYMMDD));
                advance(d);
            }
            case "go" -> goTo(d, Step.valueOf(arg));
            case "back" -> goTo(d, previous(d.getStep()));
            case "ok" -> {
                return CallbackResult.edit("已記錄", submit(d));
            }
            case "x" -> {
                drafts.delete(d);
                return CallbackResult.edit("已取消", Reply.withButtons(Reply.page("B7") + "✖️ 已取消記一筆",
                        List.of(List.of(btn("➕ 重新記一筆", "ask:add"), home()))));
            }
            default -> throw new BotException("這個按鈕已失效，請重新按 ➕ 記一筆");
        }
        return CallbackResult.edit(render(d, null));
    }

    // ---- 打字輸入（回覆提示訊息） ----

    /** 若是回覆本流程的打字提示就處理並回傳結果，否則 empty。 */
    public Optional<MessageOutcome> answer(IncomingMessage msg, String promptText) {
        Matcher m = PROMPT.matcher(promptText);
        if (!m.find()) return Optional.empty();
        EntryDraft d = load(msg.chatId(), Long.parseLong(m.group(1)), msg.fromId());
        String input = msg.text().trim();
        if (m.group(2).equals("項目")) {
            d.setItem(cleanItem(input));
        } else {
            d.setAmount(Amounts.parsePositive(input));
            d.setAmountText(null);
        }
        advance(d);

        // 新的畫面送在使用者的回覆下方，舊的畫面收起來避免重複操作
        List<MessageOutcome.Edit> edits = d.getMessageId() == null ? List.of()
                : List.of(new MessageOutcome.Edit(d.getMessageId(), Reply.text("⬇️ 記一筆流程已移到下方")));
        d.setMessageId(null);
        return Optional.of(new MessageOutcome(render(d, null), edits));
    }

    // ---- 流程控制 ----

    private EntryDraft load(long chatId, long draftId, long userId) {
        EntryDraft d = drafts.findById(draftId)
                .filter(x -> x.getChatId() == chatId)
                .orElseThrow(() -> new BotException("這個記帳流程已結束或過期，請重新按 ➕ 記一筆"));
        if (d.getUserId() != userId) {
            throw new BotException("這是 " + ledger.memberLabel(chatId, d.getUserId())
                    + " 的記帳流程，要記帳請自己按 ➕ 記一筆");
        }
        return d;
    }

    private static void advance(EntryDraft d) {
        d.setStep(d.nextMissing());
    }

    /** 回到某一步；回到金額時把目前金額放進數字鍵盤，不用重打。 */
    private static void goTo(EntryDraft d, Step step) {
        d.setStep(step);
        if (step == Step.AMOUNT && d.getAmount() != null) {
            BigDecimal a = d.getAmount().stripTrailingZeros();
            d.setAmountText(a.scale() <= 0 ? a.toBigInteger().toString() : null);
        }
    }

    private static Step previous(Step s) {
        return switch (s) {
            case MONTH, ITEM -> Step.MONTH;
            case AMOUNT -> Step.ITEM;
            case DUE -> Step.AMOUNT;
            case CONFIRM -> Step.DUE;
        };
    }

    private Reply submit(EntryDraft d) {
        if (d.nextMissing() != Step.CONFIRM) throw new BotException("還有欄位沒填完");
        Entry e = ledger.add(d.getChatId(), d.getUserId(), d.getAmount(), d.getItem(), d.getUserId(),
                d.getBillingMonth(), d.getDueDate());
        drafts.delete(d);
        return views.added(e);
    }

    /** 數字鍵盤：回傳按下後的新字串。 */
    static String press(String current, String key) {
        String s = current == null ? "" : current;
        switch (key) {
            case "bs" -> s = s.isEmpty() ? s : s.substring(0, s.length() - 1);
            case "c" -> s = "";
            default -> {
                if (!key.matches("\\d{1,3}")) throw new BotException("這個按鈕已失效");
                s = s + key;
                s = s.replaceFirst("^0+", ""); // 不允許前導 0
                if (s.length() > MAX_AMOUNT_DIGITS) throw new BotException("金額太大了");
            }
        }
        return s;
    }

    private static String cleanItem(String text) {
        String s = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) throw new BotException("項目不能是空白");
        if (s.length() > MAX_ITEM_LENGTH) throw new BotException("項目最多 " + MAX_ITEM_LENGTH + " 個字");
        return s;
    }

    private Reply prompt(EntryDraft d, String field, String hint, String placeholder, CallbackEvent ev) {
        String mention = ev.fromUsername() != null ? "@" + ev.fromUsername() + " " : "";
        return Reply.prompt("✏️ 記一筆 #D" + d.getId() + "「" + field + "」\n" + mention + hint,
                placeholder, ev.fromUsername() != null);
    }

    // ---- 畫面 ----

    private Reply render(EntryDraft d, Integer year) {
        return switch (d.getStep()) {
            case MONTH -> monthStep(d, year);
            case ITEM -> itemStep(d);
            case AMOUNT -> amountStep(d);
            case DUE -> dueStep(d);
            case CONFIRM -> confirmStep(d);
        };
    }

    /** 上方的進度：✔ 已填、▶ 目前、○ 未填。 */
    private String progress(EntryDraft d) {
        Step now = d.getStep();
        return "➕ 記一筆（" + ledger.memberLabel(d.getChatId(), d.getUserId()) + "）\n"
                + line(now, Step.MONTH, "月份", d.getBillingMonth() == null ? null : Views.formatMonth(d.getBillingMonth()))
                + line(now, Step.ITEM, "項目", d.getItem())
                + line(now, Step.AMOUNT, "金額", now == Step.AMOUNT
                ? (d.getAmountText().isEmpty() ? "0" : Amounts.format(new BigDecimal(d.getAmountText()))) + " ▌"
                : d.getAmount() == null ? null : Amounts.format(d.getAmount()))
                + line(now, Step.DUE, "繳費期限", !d.isDueSet() ? null
                : d.getDueDate() == null ? "不設定" : Views.formatDate(d.getDueDate()))
                + "──────────\n";
    }

    private static String line(Step now, Step step, String label, String value) {
        String mark = now == step ? "▶" : value != null ? "✔" : "○";
        return mark + " " + label + "：" + (value == null ? "" : value) + "\n";
    }

    private Reply monthStep(EntryDraft d, Integer yearParam) {
        YearMonth thisMonth = YearMonth.now(clock);
        YearMonth selected = d.getBillingMonth() == null ? null : YearMonth.from(d.getBillingMonth());
        int year = yearParam != null ? yearParam : selected != null ? selected.getYear() : thisMonth.getYear();
        String w = "w:" + d.getId() + ":";

        List<List<Button>> kb = new ArrayList<>();
        kb.add(List.of(btn("◀️ " + (year - 1), w + "y:" + (year - 1)),
                btn(year + " 年", w + "nop"),
                btn((year + 1) + " ▶️", w + "y:" + (year + 1))));
        for (int row = 0; row < 3; row++) {
            List<Button> r = new ArrayList<>();
            for (int col = 1; col <= 4; col++) {
                YearMonth ym = YearMonth.of(year, row * 4 + col);
                String label = ym.getMonthValue() + "月";
                if (ym.equals(selected)) label = "✔ " + label;
                else if (ym.equals(thisMonth)) label = "📍" + label;
                r.add(btn(label, w + "m:" + ym.format(YYYYMM)));
            }
            kb.add(r);
        }
        kb.add(List.of(btn("✖️ 取消", w + "x")));
        return Reply.withButtons(Reply.page("B1") + progress(d) + "① 請選擇月份（📍 為本月）", kb);
    }

    private Reply itemStep(EntryDraft d) {
        String w = "w:" + d.getId() + ":";
        Set<String> items = new LinkedHashSet<>(ledger.frequentItems(d.getChatId(), SUGGESTIONS));
        items.addAll(defaultItems);

        List<List<Button>> kb = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (String item : items) {
            String data = w + "i:" + item;
            if (data.getBytes(StandardCharsets.UTF_8).length > 64) continue; // 太長放不進按鈕
            if (kb.size() * 3 + row.size() >= SUGGESTIONS) break;
            row.add(btn(item.equals(d.getItem()) ? "✔ " + item : item, data));
            if (row.size() == 3) {
                kb.add(row);
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) kb.add(row);
        kb.add(List.of(btn("✏️ 自行輸入", w + "it")));
        kb.add(List.of(btn("⬅️ 上一步", w + "back"), btn("✖️ 取消", w + "x")));
        return Reply.withButtons(Reply.page("B2") + progress(d) + "② 請選擇項目，或按「自行輸入」", kb);
    }

    private Reply amountStep(EntryDraft d) {
        String w = "w:" + d.getId() + ":";
        List<List<Button>> kb = new ArrayList<>();
        for (int r = 0; r < 3; r++) {
            List<Button> row = new ArrayList<>();
            for (int c = 1; c <= 3; c++) {
                String n = String.valueOf(r * 3 + c);
                row.add(btn(n, w + "k:" + n));
            }
            kb.add(row);
        }
        kb.add(List.of(btn("000", w + "k:000"), btn("0", w + "k:0"), btn("⌫", w + "k:bs")));
        kb.add(List.of(btn("清除", w + "k:c"), btn("⌨️ 打字輸入", w + "kt")));
        ledger.lastAmount(d.getChatId(), d.getItem()).ifPresent(last ->
                kb.add(List.of(btn("上次「" + d.getItem() + "」" + Amounts.format(last),
                        w + "ka:" + last.stripTrailingZeros().toPlainString()))));
        kb.add(List.of(btn("⬅️ 上一步", w + "back"), btn("✅ 確定", w + "kok")));
        return Reply.withButtons(Reply.page("B3") + progress(d) + "③ 請用下方數字鍵輸入金額，再按「確定」", kb);
    }

    private Reply dueStep(EntryDraft d) {
        String w = "w:" + d.getId() + ":";
        YearMonth shown = d.getCalendarYearMonth() != null ? YearMonth.parse(d.getCalendarYearMonth())
                : d.getBillingMonth() != null ? YearMonth.from(d.getBillingMonth()) : YearMonth.now(clock);
        LocalDate today = LocalDate.now(clock);

        List<List<Button>> kb = new ArrayList<>();
        kb.add(List.of(btn("◀️", w + "dm:" + shown.minusMonths(1).format(YYYYMM)),
                btn(shown.getYear() + " 年 " + shown.getMonthValue() + " 月", w + "nop"),
                btn("▶️", w + "dm:" + shown.plusMonths(1).format(YYYYMM))));
        List<Button> header = new ArrayList<>();
        for (String wd : WEEKDAYS) header.add(btn(wd, w + "nop"));
        kb.add(header);

        int offset = shown.atDay(1).getDayOfWeek().getValue() - 1; // 週一為第一欄
        List<Button> week = new ArrayList<>();
        for (int i = 0; i < offset; i++) week.add(btn(" ", w + "nop"));
        for (int day = 1; day <= shown.lengthOfMonth(); day++) {
            LocalDate date = shown.atDay(day);
            String label = String.valueOf(day);
            if (date.equals(d.getDueDate())) label = "✔" + day;
            else if (date.equals(today)) label = "📍" + day;
            week.add(btn(label, w + "d:" + date.format(YYYYMMDD)));
            if (week.size() == 7) {
                kb.add(week);
                week = new ArrayList<>();
            }
        }
        if (!week.isEmpty()) {
            while (week.size() < 7) week.add(btn(" ", w + "nop"));
            kb.add(week);
        }
        if (d.getBillingMonth() != null) {
            LocalDate monthEnd = YearMonth.from(d.getBillingMonth()).atEndOfMonth();
            kb.add(List.of(btn("月底（" + Views.formatDate(monthEnd) + "）", w + "d:" + monthEnd.format(YYYYMMDD)),
                    btn("不設定期限", w + "d:none")));
        } else {
            kb.add(List.of(btn("不設定期限", w + "d:none")));
        }
        kb.add(List.of(btn("⬅️ 上一步", w + "back"), btn("✖️ 取消", w + "x")));
        return Reply.withButtons(Reply.page("B4") + progress(d) + "④ 請選擇繳費期限（📍 為今天）", kb);
    }

    private Reply confirmStep(EntryDraft d) {
        String w = "w:" + d.getId() + ":";
        String text = "➕ 記一筆　請確認內容\n"
                + "提交人：" + ledger.memberLabel(d.getChatId(), d.getUserId()) + "\n"
                + "月份：" + Views.formatMonth(d.getBillingMonth()) + "\n"
                + "項目：" + d.getItem() + "\n"
                + "金額：" + Amounts.format(d.getAmount()) + "\n"
                + "繳費期限：" + (d.getDueDate() == null ? "不設定" : Views.formatDate(d.getDueDate()));
        return Reply.withButtons(Reply.page("B5") + text, List.of(
                List.of(btn("✅ 確認送出", w + "ok")),
                List.of(btn("修改月份", w + "go:MONTH"), btn("修改項目", w + "go:ITEM")),
                List.of(btn("修改金額", w + "go:AMOUNT"), btn("修改期限", w + "go:DUE")),
                List.of(btn("✖️ 取消", w + "x"))));
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new BotException("這個按鈕已失效，請重新按 ➕ 記一筆");
        }
    }
}
