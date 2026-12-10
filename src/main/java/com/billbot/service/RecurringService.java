package com.billbot.service;

import com.billbot.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;

/**
 * 週期性支出（房租、房貸…）：群組共用，大家都能新增、修改、刪除。
 *
 * <p>從設定的月份起，每個月自動產生一筆未轉帳項目（屬於設定的人），一直產生到下個月，
 * 首頁的「下月」剩餘應繳就看得到。修改後，這個月起還沒轉帳的項目跟著更新；
 * 刪除後不再產生，下個月起還沒轉帳的項目一起刪除。手動刪掉的某個月不會再補。
 */
@Service
@Transactional
public class RecurringService {

    private static final int MAX_NOTE = 200;

    private final RecurringRepository recurrings;
    private final EntryRepository entries;
    private final EntryChangeRepository changes;
    private final LedgerService ledger;
    private final Clock clock;

    public RecurringService(RecurringRepository recurrings, EntryRepository entries, EntryChangeRepository changes,
                            LedgerService ledger, Clock clock) {
        this.recurrings = recurrings;
        this.entries = entries;
        this.changes = changes;
        this.ledger = ledger;
        this.clock = clock;
    }

    private YearMonth thisMonth() {
        return YearMonth.now(clock);
    }

    @Transactional(readOnly = true)
    public List<Recurring> list(long chatId) {
        return recurrings.findByChatIdAndDeletedFalseOrderByIdAsc(chatId);
    }

    @Transactional(readOnly = true)
    public Recurring find(long chatId, long id) {
        return recurrings.findByIdAndChatIdAndDeletedFalse(id, chatId)
                .orElseThrow(() -> new BotException("找不到這筆週期性支出（可能已刪除）"));
    }

    /** 新增：從這個月開始產生。 */
    public Recurring add(long chatId, long actorId, String note, BigDecimal amount, int dueDay) {
        Recurring r = recurrings.save(new Recurring(chatId, actorId, cleanNote(note), amount, checkDay(dueDay), thisMonth()));
        generate(r);
        return r;
    }

    /** 修改：這個月起還沒轉帳的項目跟著更新。 */
    public Recurring update(long chatId, long id, long actorId, String note, BigDecimal amount, int dueDay) {
        Recurring r = find(chatId, id);
        r.update(cleanNote(note), amount, checkDay(dueDay));
        for (Entry e : entries.findByRecurringIdAndPaidFalseAndDeletedFalse(r.getId())) {
            YearMonth m = YearMonth.from(e.getBillingMonth());
            if (m.isBefore(thisMonth())) continue;
            BigDecimal before = e.getAmount();
            e.syncRecurring(r.getNote(), r.getAmount(), r.dueDate(m));
            if (before.compareTo(r.getAmount()) != 0) {
                changes.save(new EntryChange(e.getId(), EntryChange.Type.SET, before, r.getAmount(), actorId));
            }
        }
        return r;
    }

    /** 刪除：不再產生；下個月起還沒轉帳的項目一起刪除，這個月之前的保留。 */
    public Recurring delete(long chatId, long id, long actorId) {
        Recurring r = find(chatId, id);
        r.markDeleted();
        for (Entry e : entries.findByRecurringIdAndPaidFalseAndDeletedFalse(r.getId())) {
            if (YearMonth.from(e.getBillingMonth()).isAfter(thisMonth())) {
                e.markDeleted();
                changes.save(new EntryChange(e.getId(), EntryChange.Type.DELETE, e.getAmount(), null, actorId));
            }
        }
        return r;
    }

    /** 補產生群組所有週期性支出到下個月為止的項目（開畫面、按按鈕前呼叫）。 */
    public void ensure(long chatId) {
        for (Recurring r : list(chatId)) generate(r);
    }

    private void generate(Recurring r) {
        YearMonth last = thisMonth().plusMonths(1);
        for (YearMonth m = r.getStartMonth(); !m.isAfter(last); m = m.plusMonths(1)) {
            if (entries.existsByRecurringIdAndBillingMonth(r.getId(), m.atDay(1))) continue;
            Entry e = ledger.add(r.getChatId(), r.getOwnerId(), r.getAmount(), r.getNote(), r.getOwnerId(), m.atDay(1), r.dueDate(m));
            e.linkRecurring(r.getId());
            entries.save(e);
        }
    }

    private static String cleanNote(String note) {
        String n = note == null ? "" : note.trim();
        if (n.isEmpty()) throw new BotException("請輸入項目名稱，例：房租");
        return n.length() > MAX_NOTE ? n.substring(0, MAX_NOTE) : n;
    }

    private static int checkDay(int day) {
        if (day < 1 || day > 31) throw new BotException("繳費日要在 1 ~ 31 號之間");
        return day;
    }
}
