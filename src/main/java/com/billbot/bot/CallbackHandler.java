package com.billbot.bot;

import com.billbot.service.Adjustment;
import com.billbot.service.Amounts;
import com.billbot.service.BotException;
import com.billbot.service.LedgerService;
import org.springframework.stereotype.Component;

/**
 * 處理按鈕。callback data 格式（Telegram 限制 64 bytes）：
 *
 * <pre>
 * menu                   首頁（上個月 / 這個月 / 下個月、記一筆、設定）
 * mo:{yyyyMM}            某個月份的帳單
 * cfg                    設定
 * me                     按的人自己的未轉帳項目
 * sum                    總覽（舊的群組合計按鈕）
 * st:{u|p}:{page}        群組所有未轉帳(u) / 已轉帳(p) 項目
 * mem:{page}             成員清單
 * l:{owner}:{u|p}:{page} 某人的未轉帳 / 已轉帳項目（舊格式 l:{owner}:{page} 視為未轉帳）
 * pay:{id}:{1|0}         標記已轉帳 / 改回未轉帳
 * e:{id}            項目詳情（精簡按鈕）
 * ed:{id}           編輯畫面（只有本人）
 * a:{id}:{+/-n}     快速增減
 * h:{id}            修改紀錄
 * d:{id}            刪除確認；dc:{id} 確定刪除
 * ask:add                開始「記一筆」引導流程（見 {@link AddWizard}）
 * w:{draftId}:...        「記一筆」引導流程的按鈕
 * ask:adj:{id} | ask:set:{id}   送出需要打字回覆的提示
 * bk / bc / bg / bi / bix / bd / bdx / ba / bb / bsd / bdd / bcd / bce / bcf、ask:card / inst / chg   信用卡帳單（見 {@link BankHandler}）
 * noop              不做事（頁碼按鈕）
 * </pre>
 */
@Component
public class CallbackHandler {

    private final LedgerService ledger;
    private final Views views;
    private final AddWizard wizard;
    private final BankHandler bank;

    public CallbackHandler(LedgerService ledger, Views views, AddWizard wizard, BankHandler bank) {
        this.ledger = ledger;
        this.views = views;
        this.wizard = wizard;
        this.bank = bank;
    }

    public CallbackResult handle(CallbackEvent ev) {
        ledger.touchMember(ev.chatId(), ev.fromId(), ev.fromUsername(), ev.fromName());
        String[] p = ev.data() == null ? new String[]{""} : ev.data().split(":");
        long chat = ev.chatId();
        try {
            return switch (p[0]) {
                case "menu" -> CallbackResult.edit(views.menu(chat, ev.fromId()));
                case "mo" -> CallbackResult.edit(views.monthView(chat, ev.fromId(), month(p, 1)));
                case "cfg" -> CallbackResult.edit(views.settings());
                case "ov" -> CallbackResult.edit(views.overview(chat, ev.fromId()));
                case "mt" -> CallbackResult.edit(views.monthTotal(chat, ev.fromId(), month(p, 1)));
                case "mp" -> CallbackResult.edit(views.monthPay(chat, ev.fromId(), month(p, 1)));
                case "mx" -> {
                    boolean toPaid = num(p, 2) == 1;
                    var e = ledger.setPaid(chat, num(p, 1), toPaid, ev.fromId());
                    yield CallbackResult.edit((toPaid ? "✅ 已轉帳：" : "❌ 改回未轉帳：") + java.util.Objects.toString(e.getNote(), "-"),
                            views.monthPay(chat, ev.fromId(), month(p, 3)));
                }
                case "w" -> wizard.handle(ev);
                case "me" -> CallbackResult.edit(views.ownerList(chat, ev.fromId(), ev.fromId(), false, 0));
                case "st" -> CallbackResult.edit(views.statusList(chat, ev.fromId(), paid(p, 1), (int) num(p, 2)));
                case "sm" -> CallbackResult.edit(views.monthStatusList(chat, paid(p, 2), (int) num(p, 3), month(p, 1)));
                case "sum" -> CallbackResult.edit(views.overview(chat, ev.fromId())); // 舊的「群組合計」按鈕
                case "mem" -> CallbackResult.edit(views.members(chat, (int) num(p, 1)));
                case "l" -> p.length == 3
                        ? CallbackResult.edit(views.ownerList(chat, num(p, 1), ev.fromId(), false, (int) num(p, 2)))
                        : CallbackResult.edit(views.ownerList(chat, num(p, 1), ev.fromId(), paid(p, 2), (int) num(p, 3)));
                case "pay" -> pay(ev, num(p, 1), num(p, 2) == 1);
                case "e" -> CallbackResult.edit(views.entryDetail(chat, num(p, 1)));
                case "ed" -> CallbackResult.edit(views.editDetail(ledger.findEditable(chat, num(p, 1), ev.fromId())));
                case "h" -> CallbackResult.edit(views.history(chat, num(p, 1)));
                case "d" -> {
                    ledger.findEditable(chat, num(p, 1), ev.fromId());
                    yield CallbackResult.edit(views.deleteConfirm(chat, num(p, 1)));
                }
                case "dc" -> CallbackResult.edit("已刪除", views.deleted(ledger.delete(chat, num(p, 1), ev.fromId())));
                case "a" -> adjust(ev, num(p, 1), p.length > 2 ? p[2] : "");
                case "ask" -> ask(ev, p);
                case "bk", "bc", "bin", "bm", "bp", "bg", "bi", "bix", "bd", "bdx", "ba", "bb", "bsd", "bdd", "bcd", "bce", "bcf", "bv" -> bank.handle(ev, p);
                case "noop" -> new CallbackResult(null, false, null, null);
                default -> CallbackResult.error("這個按鈕已失效，請重新開啟 /menu");
            };
        } catch (BotException e) {
            return CallbackResult.error(e.getMessage());
        }
    }

    private CallbackResult adjust(CallbackEvent ev, long id, String expr) {
        LedgerService.AdjustResult r = ledger.adjust(ev.chatId(), id, Adjustment.parse(expr), ev.fromId());
        String toast = expr + " ✓　" + Amounts.format(r.before()) + " → " + Amounts.format(r.after());
        return CallbackResult.edit(toast, views.editDetail(r.entry()));
    }

    private CallbackResult pay(CallbackEvent ev, long id, boolean paid) {
        var e = ledger.setPaid(ev.chatId(), id, paid, ev.fromId());
        return CallbackResult.edit(paid ? "已標記為已轉帳 ✅" : "已改回未轉帳 ❌", views.entryDetail(e));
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
            case "card", "inst", "chg", "bill" -> CallbackResult.send(bank.prompt(ev, p, mention));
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
