package com.billbot.service;

import com.billbot.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

/**
 * 信用卡帳單：群組共用一份資料，大家都能設定信用卡（結帳日、繳費期限）、記錄分期與每月新增消費。
 *
 * <p>某期應繳 = 本期分期 + 當月新增消費。按「出帳」會把應繳金額合成一筆項目（例：中信卡費）放進未轉帳清單，
 * 期限依該卡的繳費期限；之後再修改分期或消費，未轉帳的帳單金額會跟著更新。
 */
@Service
@Transactional
public class BankService {

    public static final int MAX_PERIODS = 120;
    private static final int MAX_NAME = 50;
    private static final int MAX_NOTE = 200;

    /** 某期帳單的內容。total = 當月新增消費合計，installmentTotal = 本期分期合計。 */
    public record Statement(BankCard card, YearMonth month, List<CardItem> installments, List<CardItem> charges,
                            BigDecimal total, BigDecimal installmentTotal, Optional<Entry> bill, boolean closed) {
        public boolean isEmpty() {
            return installments.isEmpty() && charges.isEmpty();
        }

        public boolean hasCharges() {
            return !charges.isEmpty();
        }

        /** 這期應繳：本期分期 + 當月新增消費。 */
        public BigDecimal amount() {
            return total.add(installmentTotal);
        }

        /** 這期還沒轉帳的金額：已出帳看帳單，未出帳看應繳。 */
        public BigDecimal remaining() {
            return bill.map(e -> e.isPaid() ? BigDecimal.ZERO : e.getAmount()).orElse(amount());
        }
    }

    /** 產生 / 更新帳單的結果；entry 為 null 表示這期沒有任何項目。 */
    public record BillResult(Entry entry, boolean created, BigDecimal before) {
    }

    private final BankCardRepository cards;
    private final CardItemRepository items;
    private final EntryRepository entries;
    private final LedgerService ledger;
    private final Clock clock;

    public BankService(BankCardRepository cards, CardItemRepository items, EntryRepository entries,
                       LedgerService ledger, Clock clock) {
        this.cards = cards;
        this.items = items;
        this.entries = entries;
        this.ledger = ledger;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    // ---- 信用卡 ----

    @Transactional(readOnly = true)
    public List<BankCard> cardsOf(long chatId, long ownerId) {
        return cards.findByChatIdAndOwnerIdAndDeletedFalseOrderByIdAsc(chatId, ownerId);
    }

    @Transactional(readOnly = true)
    public BankCard card(long chatId, long cardId) {
        return cards.findByIdAndChatIdAndDeletedFalse(cardId, chatId)
                .orElseThrow(() -> new BotException("找不到這張信用卡（可能已刪除）"));
    }

    public BankCard addCard(long chatId, long ownerId, String name, int statementDay, int dueDay) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) throw new BotException("請輸入信用卡名稱，例：中信");
        if (n.length() > MAX_NAME) n = n.substring(0, MAX_NAME);
        checkDays(statementDay, dueDay);
        String finalName = n;
        if (allCards(chatId).stream().anyMatch(c -> c.getName().equals(finalName))) {
            throw new BotException("群組裡已經有一張叫「" + finalName + "」的信用卡了");
        }
        return cards.save(new BankCard(chatId, ownerId, n, statementDay, dueDay));
    }

    public BankCard setDays(long chatId, long cardId, long actorId, int statementDay, int dueDay) {
        BankCard c = owned(chatId, cardId, actorId);
        checkDays(statementDay, dueDay);
        c.setDays(statementDay, dueDay);
        return c;
    }

    /** 群組所有的信用卡（大家共用），依新增順序。 */
    @Transactional(readOnly = true)
    public List<BankCard> allCards(long chatId) {
        return cards.findByChatIdAndDeletedFalseOrderByIdAsc(chatId);
    }

    public BankCard deleteCard(long chatId, long cardId, long actorId) {
        BankCard c = owned(chatId, cardId, actorId);
        c.markDeleted();
        return c;
    }

    // ---- 分期 / 新增消費 ----

    /** 新增分期：month 這期帳單是第 currentPeriod 期。 */
    public CardItem addInstallment(long chatId, long cardId, long actorId, String note, BigDecimal perPeriod,
                                   int totalPeriods, int currentPeriod, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        checkPeriods(totalPeriods, currentPeriod);
        CardItem item = items.save(CardItem.installment(c.getId(), cleanNote(note), perPeriod, totalPeriods,
                currentPeriod, month, actorId));
        refreshBills(c, actorId);
        return item;
    }

    /** 修改分期：month 這期帳單是第 currentPeriod 期。 */
    public CardItem updateInstallment(long chatId, long itemId, long actorId, String note, BigDecimal perPeriod,
                                      int totalPeriods, int currentPeriod, YearMonth month) {
        CardItem item = item(chatId, itemId);
        if (!item.isInstallment()) throw new BotException("這筆不是分期");
        checkPeriods(totalPeriods, currentPeriod);
        item.updateInstallment(cleanNote(note), perPeriod, totalPeriods, currentPeriod, month);
        refreshBills(card(chatId, item.getCardId()), actorId);
        return item;
    }

    /** 修改當月消費的金額與說明。 */
    public CardItem updateCharge(long chatId, long itemId, long actorId, String note, BigDecimal amount) {
        CardItem item = item(chatId, itemId);
        if (item.isInstallment()) throw new BotException("這筆是分期，請用修改分期");
        item.updateCharge(cleanNote(note), amount);
        refreshBills(card(chatId, item.getCardId()), actorId);
        return item;
    }

    public CardItem addCharge(long chatId, long cardId, long actorId, String note, BigDecimal amount, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        CardItem item = items.save(CardItem.charge(c.getId(), cleanNote(note), amount, month, actorId));
        refreshBills(c, actorId);
        return item;
    }

    @Transactional(readOnly = true)
    public CardItem item(long chatId, long itemId) {
        CardItem item = items.findByIdAndDeletedFalse(itemId)
                .orElseThrow(() -> new BotException("找不到這筆（可能已刪除）"));
        card(chatId, item.getCardId()); // 確認是這個群組的卡
        return item;
    }

    public CardItem deleteItem(long chatId, long itemId, long actorId) {
        CardItem item = item(chatId, itemId);
        BankCard c = card(chatId, item.getCardId());
        item.markDeleted();
        refreshBills(c, actorId);
        return item;
    }

    // ---- 帳單 ----

    @Transactional(readOnly = true)
    public Statement statement(BankCard c, YearMonth month) {
        List<CardItem> active = items.findByCardIdAndDeletedFalseOrderByIdAsc(c.getId()).stream()
                .filter(i -> i.appliesTo(month)).toList();
        List<CardItem> installments = active.stream().filter(CardItem::isInstallment).toList();
        List<CardItem> charges = active.stream().filter(i -> !i.isInstallment()).toList();
        return new Statement(c, month, installments, charges, sum(charges), sum(installments),
                bill(c, month), c.isClosed(month, today()));
    }

    @Transactional(readOnly = true)
    public Optional<Entry> bill(BankCard c, YearMonth month) {
        return entries.findFirstByCardIdAndBillingMonthAndDeletedFalse(c.getId(), month.atDay(1));
    }

    /**
     * 給未轉帳清單顯示的信用卡帳單提醒（都是還沒出帳的期數）：上一期與目前這期，有分期或消費就提醒。
     * ownerId 為 null 表示群組所有卡。
     */
    @Transactional(readOnly = true)
    public List<Statement> pendingStatements(long chatId, Long ownerId) {
        List<BankCard> list = ownerId == null ? allCards(chatId) : cardsOf(chatId, ownerId);
        LocalDate today = today();
        List<Statement> result = new java.util.ArrayList<>();
        for (BankCard c : list) {
            YearMonth open = c.openMonth(today);
            for (YearMonth m : List.of(open.minusMonths(1), open)) {
                if (m.equals(open.minusMonths(1)) && createdAfterStatement(c, m)) continue;
                Statement s = statement(c, m);
                if (s.bill().isEmpty() && !s.isEmpty()) result.add(s);
            }
        }
        result.sort(java.util.Comparator.comparing((Statement s) -> s.card().dueDate(s.month())));
        return result;
    }

    /**
     * 分期餘額：這張卡所有分期還沒轉帳的期數總額。
     * 目前這期之後的期數都算（已轉帳的除外）；之前的期數只算已出帳未轉帳的，
     * 以及剛結帳、還沒出帳的上一期（卡片在那期結帳日之後才建立的不算）。
     */
    @Transactional(readOnly = true)
    public BigDecimal installmentBalance(BankCard c) {
        YearMonth open = c.openMonth(today());
        java.util.Map<YearMonth, Boolean> paid = new java.util.HashMap<>();
        for (Entry e : entries.findByCardIdAndDeletedFalse(c.getId())) {
            if (e.getBillingMonth() != null) paid.put(YearMonth.from(e.getBillingMonth()), e.isPaid());
        }
        YearMonth prev = open.minusMonths(1);
        boolean prevCounts = !createdAfterStatement(c, prev);
        BigDecimal sum = BigDecimal.ZERO;
        for (CardItem i : items.findByCardIdAndDeletedFalseOrderByIdAsc(c.getId())) {
            if (!i.isInstallment()) continue;
            for (YearMonth m = i.getStartMonth(); !m.isAfter(i.getLastMonth()); m = m.plusMonths(1)) {
                Boolean p = paid.get(m);
                boolean counts = !m.isBefore(open) ? !Boolean.TRUE.equals(p)
                        : p != null ? !p : m.equals(prev) && prevCounts;
                if (counts) sum = sum.add(i.getAmount());
            }
        }
        return sum;
    }

    /** 出帳：把這期應繳（分期 + 當月消費）產生成帳單；已出帳且未轉帳的就更新金額。 */
    public BillResult generateBill(long chatId, long cardId, long actorId, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        Optional<Entry> existing = bill(c, month);
        if (existing.isPresent() && existing.get().isPaid()) {
            throw new BotException("這期帳單已標記為已轉帳，不會再更新金額");
        }
        return syncBill(c, month, actorId);
    }

    /** 取消出帳：刪除這期還沒轉帳的帳單。 */
    public Entry cancelBill(long chatId, long cardId, long actorId, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        Entry e = bill(c, month).orElseThrow(() -> new BotException("這期還沒出帳"));
        if (e.isPaid()) throw new BotException("這期已轉帳，要先改回未轉帳才能取消出帳");
        ledger.delete(chatId, e.getId(), actorId);
        return e;
    }

    private boolean createdAfterStatement(BankCard c, YearMonth month) {
        return c.statementDate(month).isBefore(LocalDate.ofInstant(c.getCreatedAt(), clock.getZone()));
    }

    /** 分期或消費有變動：這張卡已出帳、未轉帳的帳單都依目前內容更新金額。 */
    private void refreshBills(BankCard c, long actorId) {
        for (Entry e : entries.findByCardIdAndPaidFalseAndDeletedFalse(c.getId())) {
            if (e.getBillingMonth() != null) syncBill(c, YearMonth.from(e.getBillingMonth()), actorId);
        }
    }

    private BillResult syncBill(BankCard c, YearMonth month, long actorId) {
        Statement s = statement(c, month);
        Optional<Entry> existing = s.bill();
        if (existing.isEmpty()) {
            if (s.isEmpty()) return new BillResult(null, false, null);
            Entry e = ledger.add(c.getChatId(), c.getOwnerId(), s.amount(), c.billNote(), actorId,
                    month.atDay(1), c.dueDate(month));
            e.linkCard(c.getId());
            return new BillResult(e, true, null);
        }
        Entry e = existing.get();
        BigDecimal before = e.getAmount();
        if (s.isEmpty()) {
            ledger.delete(c.getChatId(), e.getId(), actorId);
            return new BillResult(null, false, before);
        }
        if (before.compareTo(s.amount()) != 0) {
            ledger.adjust(c.getChatId(), e.getId(), new Adjustment(Adjustment.Op.SET, s.amount()), actorId);
        }
        return new BillResult(e, false, before);
    }

    /** 群組共用一份資料，大家都能修改。 */
    private BankCard owned(long chatId, long cardId, long actorId) {
        return card(chatId, cardId);
    }

    private static void checkPeriods(int totalPeriods, int currentPeriod) {
        if (totalPeriods < 2 || totalPeriods > MAX_PERIODS) {
            throw new BotException("總期數要在 2 ~ " + MAX_PERIODS + " 之間");
        }
        if (currentPeriod < 1 || currentPeriod > totalPeriods) {
            throw new BotException("目前期數要在 1 ~ " + totalPeriods + " 之間");
        }
    }

    private static void checkDays(int statementDay, int dueDay) {
        if (statementDay < 1 || statementDay > 31 || dueDay < 1 || dueDay > 31) {
            throw new BotException("結帳日和繳費期限要是 1 ~ 31 號");
        }
        if (statementDay == dueDay) throw new BotException("結帳日和繳費期限不能是同一天");
    }

    private static BigDecimal sum(List<CardItem> list) {
        return list.stream().map(CardItem::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String cleanNote(String note) {
        if (note == null || note.isBlank()) return null;
        String n = note.trim();
        return n.length() > MAX_NOTE ? n.substring(0, MAX_NOTE) : n;
    }
}
