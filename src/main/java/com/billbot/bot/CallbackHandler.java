package com.billbot.bot;

import com.billbot.service.Adjustment;
import com.billbot.service.Amounts;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import com.billbot.service.RecurringService;
import org.springframework.stereotype.Component;

/**
 * 處理按鈕。callback data 格式（Telegram 限制 64 bytes）：
 *
 * <pre>
 * menu                   首頁（上個月 / 這個月 / 下個月剩餘應繳、信用卡、總覽、設定、新增單筆支付）
 * cfg                    設定（信用卡，見 {@link BankHandler}）
 * ov                     總覽
 * rm:{yyyyMM}            某個月份的剩餘應繳明細
 * me                     按的人自己的未轉帳項目
 * sum                    總覽（舊的群組合計按鈕）
 * st:{u|p}:{page}        群組所有未轉帳(u) / 已轉帳(p) 項目
 * mem:{page}             成員清單
 * l:{owner}:{u|p}:{page} 某人的未轉帳 / 已轉帳項目（舊格式 l:{owner}:{page} 視為未轉帳）
 * pay:{id}:{1|0}[:back]  標記已轉帳 / 改回未轉帳
 * e:{id}[:back]     項目詳情（精簡按鈕）；back 是點進來的畫面（例 rm:202612、st:u:0），返回時回到那裡
 * ed:{id}[:back]    編輯畫面
 * a:{id}:{+/-n}[:back]  快速增減
 * h:{id}            修改紀錄
 * d:{id}            刪除確認；dc:{id} 確定刪除
 * ask:add                開始「記一筆」引導流程（見 {@link AddWizard}）
 * w:{draftId}:...        「記一筆」引導流程的按鈕
 * ask:adj:{id} | ask:set:{id}   送出需要打字回覆的提示
 * bk / bs / bc / bin / bch / bo / bp / bg / bi / bix / bd / bdx / ba / bb / bsd / bdd / bcd / bce / bcf、ask:card / inst / chg / ei   信用卡（見 {@link BankHandler}）
 * rc / rd / rdx、ask:rec / re   週期性支出（見 {@link RecurringHandler}）
 * noop              不做事（頁碼按鈕）
 * </pre>
 */
@Component
public class CallbackHandler {

    private final LedgerService ledger;
    private final Views views;
    private final AddWizard wizard;
    private final BankHandler bank;
    private final RecurringHandler recurring;
    private final RecurringService recurrings;

    public CallbackHandler(LedgerService ledger, Views views, AddWizard wizard, BankHandler bank,
                           RecurringHandler recurring, RecurringService recurrings) {
        this.ledger = ledger;
        this.views = views;
        this.wizard = wizard;
        this.bank = bank;
        this.recurring = recurring;
        this.recurrings = recurrings;
    }

    public CallbackResult handle(CallbackEvent ev) {
        ledger.touchMember(ev.chatId(), ev.fromId(), ev.fromUsername(), ev.fromName());
        recurrings.ensure(ev.chatId()); // 週期性支出補產生到下個月
        String[] p = ev.data() == null ? new String[]{""} : ev.data().split(":");
        long chat = ev.chatId();
        try {
            return switch (p[0]) {
                case "menu" -> CallbackResult.edit(views.menu(chat, ev.fromId()));
                case "cfg" -> CallbackResult.edit(bank.cards(chat, null));
                case "rm" -> CallbackResult.edit(views.monthRemaining(chat, month(p, 1)));
                case "ov" -> CallbackResult.edit(views.overview(chat, ev.fromId()));
                case "w" -> wizard.handle(ev);
                case "me" -> CallbackResult.edit(views.ownerList(chat, ev.fromId(), ev.fromId(), false, 0));
                case "st" -> CallbackResult.edit(views.statusList(chat, ev.fromId(), paid(p, 1), (int) num(p, 2)));
                case "sm" -> CallbackResult.edit(views.monthStatusList(chat, paid(p, 2), (int) num(p, 3), month(p, 1)));
                case "sum" -> CallbackResult.edit(views.overview(chat, ev.fromId())); // 舊的「群組合計」按鈕
                case "mem" -> CallbackResult.edit(views.members(chat, (int) num(p, 1)));
                case "l" -> p.length == 3
                        ? CallbackResult.edit(views.ownerList(chat, num(p, 1), ev.fromId(), false, (int) num(p, 2)))
                        : CallbackResult.edit(views.ownerList(chat, num(p, 1), ev.fromId(), paid(p, 2), (int) num(p, 3)));
                case "pay" -> pay(ev, num(p, 1), num(p, 2) == 1, rest(p, 3));
                case "e" -> CallbackResult.edit(views.entryDetail(ledger.find(chat, num(p, 1)), rest(p, 2)));
                case "ed" -> CallbackResult.edit(views.editDetail(ledger.findEditable(chat, num(p, 1), ev.fromId()), rest(p, 2)));
                case "h" -> CallbackResult.edit(views.history(chat, num(p, 1)));
                case "d" -> {
                    ledger.findEditable(chat, num(p, 1), ev.fromId());
                    yield CallbackResult.edit(views.deleteConfirm(chat, num(p, 1)));
                }
                case "dc" -> CallbackResult.edit("已刪除", views.deleted(ledger.delete(chat, num(p, 1), ev.fromId())));
                case "a" -> adjust(ev, num(p, 1), p.length > 2 ? p[2] : "", rest(p, 3));
                case "ask" -> ask(ev, p);
                case "bk", "bs", "bc", "bm", "bin", "bch", "bo", "bp", "bg", "bi", "bix", "bd", "bdx", "ba", "bb", "bsd", "bdd", "bcd", "bce", "bcf" -> bank.handle(ev, p);
                case "rc", "rd", "rdx" -> recurring.handle(ev, p);
                case "noop" -> new CallbackResult(null, false, null, null);
                default -> CallbackResult.error("這個按鈕已失效，請重新開啟 /menu");
            };
        } catch (BotException e) {
            return CallbackResult.error(e.getMessage());
        }
    }

    /** p[i] 之後的部分接回原本的 callback data（返回目標），沒有就是 null。 */
    private static String rest(String[] p, int i) {
        return p.length > i ? String.join(":", java.util.Arrays.copyOfRange(p, i, p.length)) : null;
    }

    private CallbackResult adjust(CallbackEvent ev, long id, String expr, String back) {
        LedgerService.AdjustResult r = ledger.adjust(ev.chatId(), id, Adjustment.parse(expr), ev.fromId());
        String toast = expr + " ✓　" + Amounts.format(r.before()) + " → " + Amounts.format(r.after());
        return CallbackResult.edit(toast, views.editDetail(r.entry(), back));
    }

    private CallbackResult pay(CallbackEvent ev, long id, boolean paid, String back) {
        var e = ledger.setPaid(ev.chatId(), id, paid, ev.fromId());
        return CallbackResult.edit(paid ? "已標記為已轉帳 ✅" : "已改回未轉帳 ❌", views.entryDetail(e, back));
    }

    private CallbackResult ask(CallbackEvent ev, String[] p) {
        String mention = ev.fromUsername() != null ? "@" + ev.fromUsername() : null;
        String what = p.length > 1 ? p[1] : "";
        return switch (what) {
            case "add" -> CallbackResult.send(wizard.start(ev.chatId(), ev.fromId()));
            case "adj" -> {
                ledger.findEditable(ev.chatId(), num(p, 2), ev.fromId());
                yield CallbackResult.send(views.adjustPrompt(ev.chatId(), num(p, 2), mention));
            }
            case "set" -> {
                ledger.findEditable(ev.chatId(), num(p, 2), ev.fromId());
                yield CallbackResult.send(views.setPrompt(ev.chatId(), num(p, 2), mention));
            }
            case "card", "inst", "chg", "ei" -> CallbackResult.send(bank.prompt(ev, p, mention));
            case "rec", "re" -> CallbackResult.send(recurring.prompt(ev, p, mention));
            default -> CallbackResult.error("這個按鈕已失效，請重新開啟 /menu");
        };
    }

    private static boolean paid(String[] p, int i) {
        if (p.length <= i || !(p[i].equals("p") || p[i].equals("u"))) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
        return p[i].equals("p");
    }

    private static java.time.YearMonth month(String[] p, int i) {
        try {
            return java.time.YearMonth.parse(p[i], java.time.format.DateTimeFormatter.ofPattern("yyyyMM"));
        } catch (RuntimeException e) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
    }

    private static long num(String[] p, int i) {
        try {
            return Long.parseLong(p[i]);
        } catch (RuntimeException e) {
            throw new BotException("這個按鈕已失效，請重新開啟 /menu");
        }
    }
}
