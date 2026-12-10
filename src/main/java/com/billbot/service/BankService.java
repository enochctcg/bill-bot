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
 * 信用卡帳單：每人設定自己的信用卡（結帳日、繳費期限），記錄分期與每期新增消費。
 *
 * <p>帳單只記「本期總帳」：某期結帳後，該期記的總帳金額會合成一筆項目（例：中信卡費）放進未轉帳清單，
 * 期限依該卡的繳費期限；之後再修改該期總帳，未轉帳的帳單金額會跟著更新。
 * 分期只做參考（每期金額、第幾期），不計入合計（銀行的總帳本來就已包含分期）。
 */
@Service
@Transactional
public class BankService {

    public static final int MAX_PERIODS = 120;
    private static final int MAX_NAME = 50;
    private static final int MAX_NOTE = 200;

    /**
     * 某期帳單的內容。total 只算本期總帳（charges），分期另計在 installmentTotal，不計入合計。
     */
    public record Statement(BankCard card, YearMonth month, List<CardItem> installments, List<CardItem> charges,
                            BigDecimal total, BigDecimal installmentTotal, Optional<Entry> bill, boolean closed) {
        public boolean isEmpty() {
            return installments.isEmpty() && charges.isEmpty();
        }

        /** 有記本期總帳，才會產生帳單。 */
        public boolean hasCharges() {
            return !charges.isEmpty();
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
        if (cardsOf(chatId, ownerId).stream().anyMatch(c -> c.getName().equals(finalName))) {
            throw new BotException("你已經有一張叫「" + finalName + "」的信用卡了");
        }
        return cards.save(new BankCard(chatId, ownerId, n, statementDay, dueDay));
    }

    public BankCard setDays(long chatId, long cardId, long actorId, int statementDay, int dueDay) {
        BankCard c = owned(chatId, cardId, actorId);
        checkDays(statementDay, dueDay);
        c.setDays(statementDay, dueDay);
        return c;
    }

    public BankCard setPublic(long chatId, long cardId, long actorId, boolean publicCard) {
        BankCard c = owned(chatId, cardId, actorId);
        c.setPublicCard(publicCard);
        return c;
    }

    /** 群組裡 viewerId 看得到的信用卡：自己的全部 + 別人公開的；自己的排前面。 */
    @Transactional(readOnly = true)
    public List<BankCard> visibleCards(long chatId, long viewerId) {
        return cards.findByChatIdAndDeletedFalseOrderByIdAsc(chatId).stream()
                .filter(c -> c.viewableBy(viewerId))
                .sorted(java.util.Comparator.comparing((BankCard c) -> c.getOwnerId() != viewerId)
                        .thenComparing(BankCard::getOwnerId)
                        .thenComparing(BankCard::getId))
                .toList();
    }

    /** 只有本人能操作的畫面（修改日期、刪除確認、新增提示）先檢查。 */
    @Transactional(readOnly = true)
    public BankCard ownedCard(long chatId, long cardId, long actorId) {
        return owned(chatId, cardId, actorId);
    }

    /** 查看卡片明細：不公開的卡只有本人能看。 */
    @Transactional(readOnly = true)
    public BankCard viewable(long chatId, long cardId, long viewerId) {
        BankCard c = card(chatId, cardId);
        if (!c.viewableBy(viewerId)) {
            throw new BotException("這是 " + ledger.memberLabel(chatId, c.getOwnerId()) + " 不公開的信用卡，只有本人可以查看");
        }
        return c;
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
        if (totalPeriods < 2 || totalPeriods > MAX_PERIODS) {
            throw new BotException("總期數要在 2 ~ " + MAX_PERIODS + " 之間");
        }
        if (currentPeriod < 1 || currentPeriod > totalPeriods) {
            throw new BotException("目前期數要在 1 ~ " + totalPeriods + " 之間");
        }
        // 分期只做參考，不影響帳單金額
        return items.save(CardItem.installment(c.getId(), cleanNote(note), perPeriod, totalPeriods,
                currentPeriod, month, actorId));
    }

    public CardItem addCharge(long chatId, long cardId, long actorId, String note, BigDecimal amount, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        CardItem item = items.save(CardItem.charge(c.getId(), cleanNote(note), amount, month, actorId));
        refreshExistingBill(c, month, actorId);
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
        BankCard c = owned(chatId, item.getCardId(), actorId);
        item.markDeleted();
        if (!item.isInstallment()) refreshExistingBill(c, item.getStartMonth(), actorId);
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
     * 給未轉帳清單顯示的信用卡帳單提醒（都是還沒產生帳單的期數）：
     * <ul>
     *   <li>目前這期（還沒出帳）：有記總帳或有分期就提醒</li>
     *   <li>上一期（已結帳，且結帳日在設定這張卡之後）：有記總帳才提醒</li>
     * </ul>
     * ownerId 為 null 表示群組所有人；不公開的卡只有 viewerId 是本人時才列出。
     */
    @Transactional(readOnly = true)
    public List<Statement> pendingStatements(long chatId, Long ownerId, long viewerId) {
        List<BankCard> list = ownerId == null
                ? cards.findByChatIdAndDeletedFalseOrderByIdAsc(chatId)
                : cardsOf(chatId, ownerId);
        LocalDate today = today();
        List<Statement> result = new java.util.ArrayList<>();
        for (BankCard c : list) {
            if (!c.viewableBy(viewerId)) continue;
            YearMonth open = c.openMonth(today);
            Statement last = statement(c, open.minusMonths(1));
            if (!createdAfterStatement(c, last.month()) && last.hasCharges() && last.bill().isEmpty()) result.add(last);
            Statement current = statement(c, open);
            if (current.bill().isEmpty() && (current.hasCharges() || !current.installments().isEmpty())) result.add(current);
        }
        result.sort(java.util.Comparator.comparing((Statement s) -> s.card().dueDate(s.month())));
        return result;
    }

    /**
     * 這張卡還沒轉帳的金額：已產生但未轉帳的帳單，加上上一期（已結帳）與本期還沒產生帳單的消費。
     * 分期不另外算（銀行總帳已包含）。
     */
    @Transactional(readOnly = true)
    public BigDecimal unpaidAmount(BankCard c) {
        BigDecimal sum = entries.findByCardIdAndPaidFalseAndDeletedFalse(c.getId()).stream()
                .map(Entry::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        YearMonth open = c.openMonth(today());
        for (YearMonth m : List.of(open.minusMonths(1), open)) {
            Statement s = statement(c, m);
            if (s.bill().isEmpty() && s.hasCharges()) sum = sum.add(s.total());
        }
        return sum;
    }

    /**
     * 月份總覽用：viewerId 看得到的信用卡在 month 這期還沒產生帳單、但有記總帳或分期的帳單。
     */
    @Transactional(readOnly = true)
    public List<Statement> monthStatements(long chatId, YearMonth month, long viewerId) {
        List<Statement> result = new java.util.ArrayList<>();
        for (BankCard c : visibleCards(chatId, viewerId)) {
            Statement s = statement(c, month);
            if (s.bill().isEmpty() && (s.hasCharges() || !s.installments().isEmpty())) result.add(s);
        }
        result.sort(java.util.Comparator.comparing((Statement s) -> s.card().dueDate(s.month())));
        return result;
    }

    /**
     * 結帳日在某月份、看得到且有內容（總帳、分期或已產生帳單）的信用卡帳單，依繳費期限排序。
     * 例：中信 12/25 結帳、1/10 繳費，算在 12 月。
     */
    @Transactional(readOnly = true)
    public List<Statement> monthCards(long chatId, YearMonth month, long viewerId) {
        List<Statement> result = new java.util.ArrayList<>();
        for (BankCard c : visibleCards(chatId, viewerId)) {
            Statement s = statement(c, month);
            if (s.bill().isPresent() || s.hasCharges() || !s.installments().isEmpty()) result.add(s);
        }
        result.sort(java.util.Comparator.comparing((Statement s) -> s.card().dueDate(s.month())));
        return result;
    }

    /** 手動產生 / 更新某期帳單（未結帳的月份也可以先產生）。 */
    public BillResult generateBill(long chatId, long cardId, long actorId, YearMonth month) {
        BankCard c = owned(chatId, cardId, actorId);
        Optional<Entry> existing = bill(c, month);
        if (existing.isPresent() && existing.get().isPaid()) {
            throw new BotException("這期帳單已標記為已轉帳，不會再更新金額");
        }
        return syncBill(c, month, actorId);
    }

    /** 已結帳但還沒有帳單的最近一期，自動產生帳單。回傳新產生的數量。 */
    public int closeStatements() {
        int created = 0;
        LocalDate today = today();
        for (BankCard c : cards.findByDeletedFalse()) {
            YearMonth last = c.openMonth(today).minusMonths(1);
            // 卡片建立之前就已結帳的月份不補產生
            if (createdAfterStatement(c, last)) continue;
            if (bill(c, last).isEmpty() && syncBill(c, last, c.getOwnerId()).created()) created++;
        }
        return created;
    }

    private boolean createdAfterStatement(BankCard c, YearMonth month) {
        return c.statementDate(month).isBefore(LocalDate.ofInstant(c.getCreatedAt(), clock.getZone()));
    }

    /** 帳單已存在且未轉帳時，依目前的本期總帳更新金額。 */
    private void refreshExistingBill(BankCard c, YearMonth month, long actorId) {
        bill(c, month).filter(e -> !e.isPaid()).ifPresent(e -> syncBill(c, month, actorId));
    }

    private BillResult syncBill(BankCard c, YearMonth month, long actorId) {
        Statement s = statement(c, month);
        Optional<Entry> existing = s.bill();
        if (existing.isEmpty()) {
            if (!s.hasCharges()) return new BillResult(null, false, null);
            Entry e = ledger.add(c.getChatId(), c.getOwnerId(), s.total(), c.billNote(), actorId,
                    month.atDay(1), c.dueDate(month));
            e.linkCard(c.getId());
            return new BillResult(e, true, null);
        }
        Entry e = existing.get();
        BigDecimal before = e.getAmount();
        if (!s.hasCharges()) {
            ledger.delete(c.getChatId(), e.getId(), actorId);
            return new BillResult(null, false, before);
        }
        if (before.compareTo(s.total()) != 0) {
            ledger.adjust(c.getChatId(), e.getId(), new Adjustment(Adjustment.Op.SET, s.total()), actorId);
        }
        return new BillResult(e, false, before);
    }

    private BankCard owned(long chatId, long cardId, long actorId) {
        BankCard c = card(chatId, cardId);
        if (c.getOwnerId() != actorId) {
            throw new BotException("這是 " + ledger.memberLabel(chatId, c.getOwnerId()) + " 的信用卡，只有本人可以修改");
        }
        return c;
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
