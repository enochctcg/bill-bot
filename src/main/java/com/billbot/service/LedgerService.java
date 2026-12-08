package com.billbot.service;

import com.billbot.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class LedgerService {

    public record AdjustResult(Entry entry, BigDecimal before, BigDecimal after) {
    }

    /** 某人未轉帳 / 已轉帳的合計。 */
    public record OwnerTotal(Long ownerId, BigDecimal unpaid, BigDecimal paid) {
        public BigDecimal total() {
            return unpaid.add(paid);
        }
    }

    private final EntryRepository entries;
    private final EntryChangeRepository changes;
    private final MemberRepository members;

    public LedgerService(EntryRepository entries, EntryChangeRepository changes, MemberRepository members) {
        this.entries = entries;
        this.changes = changes;
        this.members = members;
    }

    /** 記下(或更新)群組成員的名字，讓之後能用 @username 找到人。 */
    public void touchMember(Long chatId, Long userId, String username, String displayName) {
        Member m = members.findByChatIdAndUserId(chatId, userId)
                .orElseGet(() -> new Member(chatId, userId));
        m.update(username, displayName);
        members.save(m);
    }

    @Transactional(readOnly = true)
    public Optional<Member> findMemberByUsername(Long chatId, String username) {
        String u = username.startsWith("@") ? username.substring(1) : username;
        return members.findFirstByChatIdAndUsernameLower(chatId, u.toLowerCase());
    }

    @Transactional(readOnly = true)
    public String memberLabel(Long chatId, Long userId) {
        return members.findByChatIdAndUserId(chatId, userId).map(Member::label).orElse("user" + userId);
    }

    public Entry add(Long chatId, Long ownerId, BigDecimal amount, String note, Long actorId) {
        return add(chatId, ownerId, amount, note, actorId, null, null);
    }

    public Entry add(Long chatId, Long ownerId, BigDecimal amount, String note, Long actorId,
                     LocalDate billingMonth, LocalDate dueDate) {
        Entry e = entries.save(new Entry(chatId, ownerId, amount, note, actorId, billingMonth, dueDate));
        changes.save(new EntryChange(e.getId(), EntryChange.Type.CREATE, null, amount, actorId));
        return e;
    }

    @Transactional(readOnly = true)
    public List<Entry> list(Long chatId, Long ownerId) {
        return entries.findByChatIdAndOwnerIdAndDeletedFalseOrderByIdAsc(chatId, ownerId);
    }

    @Transactional(readOnly = true)
    public BigDecimal total(Long chatId, Long ownerId) {
        return entries.sumByOwner(chatId, ownerId);
    }

    @Transactional(readOnly = true)
    public BigDecimal total(Long chatId, Long ownerId, boolean paid) {
        return entries.sumByOwnerAndPaid(chatId, ownerId, paid);
    }

    /** 群組裡某種轉帳狀態的所有項目。 */
    @Transactional(readOnly = true)
    public List<Entry> listByStatus(Long chatId, boolean paid) {
        return entries.findByChatIdAndPaidAndDeletedFalseOrderByIdAsc(chatId, paid);
    }

    /** 群組某個月份（記帳月份）的所有項目。 */
    @Transactional(readOnly = true)
    public List<Entry> listByMonth(Long chatId, java.time.YearMonth month) {
        return entries.findByChatIdAndBillingMonthAndDeletedFalseOrderByIdAsc(chatId, month.atDay(1));
    }

    /** 每個人的未轉帳 / 已轉帳合計，未轉帳多的排前面。 */
    @Transactional(readOnly = true)
    public List<OwnerTotal> summary(Long chatId) {
        Map<Long, BigDecimal[]> byOwner = new LinkedHashMap<>();
        for (Object[] row : entries.sumGroupByOwnerAndPaid(chatId)) {
            BigDecimal[] sums = byOwner.computeIfAbsent((Long) row[0], k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            sums[Boolean.TRUE.equals(row[1]) ? 1 : 0] = (BigDecimal) row[2];
        }
        List<OwnerTotal> result = new ArrayList<>();
        byOwner.forEach((owner, s) -> result.add(new OwnerTotal(owner, s[0], s[1])));
        result.sort(Comparator.comparing(OwnerTotal::unpaid).thenComparing(OwnerTotal::paid).reversed());
        return result;
    }

    public Entry setPaid(Long chatId, Long entryId, boolean paid, Long actorId) {
        Entry e = get(chatId, entryId);
        if (e.isPaid() == paid) {
            throw new BotException("#" + entryId + " 已經是" + (paid ? "已轉帳" : "未轉帳") + "狀態");
        }
        e.setPaid(paid);
        changes.save(new EntryChange(e.getId(), paid ? EntryChange.Type.PAID : EntryChange.Type.UNPAID,
                e.getAmount(), e.getAmount(), actorId));
        return e;
    }

    public AdjustResult adjust(Long chatId, Long entryId, Adjustment adj, Long actorId) {
        Entry e = get(chatId, entryId);
        requireOwner(e, actorId);
        BigDecimal before = e.getAmount();
        BigDecimal after = adj.apply(before);
        if (after.signum() < 0) {
            throw new BotException("調整後金額會變成負數（" + Amounts.format(after) + "），已取消");
        }
        e.setAmount(after);
        changes.save(new EntryChange(e.getId(), adj.op().changeType, before, after, actorId));
        return new AdjustResult(e, before, after);
    }

    public Entry delete(Long chatId, Long entryId, Long actorId) {
        Entry e = get(chatId, entryId);
        requireOwner(e, actorId);
        e.markDeleted();
        changes.save(new EntryChange(e.getId(), EntryChange.Type.DELETE, e.getAmount(), null, actorId));
        return e;
    }

    @Transactional(readOnly = true)
    public List<EntryChange> history(Long chatId, Long entryId) {
        // 只能看自己群組的紀錄（已刪除的也可以看）
        Entry e = entries.findById(entryId)
                .filter(x -> x.getChatId().equals(chatId))
                .orElseThrow(() -> new BotException("找不到編號 #" + entryId + " 的項目"));
        return changes.findByEntryIdOrderByIdAsc(e.getId());
    }

    /** 群組裡最常用的項目名稱（給「記一筆」的建議按鈕用）。 */
    @Transactional(readOnly = true)
    public List<String> frequentItems(Long chatId, int limit) {
        return entries.frequentNotes(chatId, PageRequest.of(0, limit)).stream()
                .map(row -> (String) row[0])
                .toList();
    }

    /** 這個項目上一次記的金額。 */
    @Transactional(readOnly = true)
    public Optional<BigDecimal> lastAmount(Long chatId, String item) {
        return entries.findFirstByChatIdAndNoteAndDeletedFalseOrderByIdDesc(chatId, item).map(Entry::getAmount);
    }

    @Transactional(readOnly = true)
    public Entry find(Long chatId, Long entryId) {
        return get(chatId, entryId);
    }

    /** 只有項目本人可以編輯（增減、設定金額、刪除）。 */
    @Transactional(readOnly = true)
    public Entry findEditable(Long chatId, Long entryId, Long actorId) {
        Entry e = get(chatId, entryId);
        requireOwner(e, actorId);
        return e;
    }

    private void requireOwner(Entry e, Long actorId) {
        if (!e.getOwnerId().equals(actorId)) {
            throw new BotException("這是 " + memberLabel(e.getChatId(), e.getOwnerId()) + " 的項目，只有本人可以編輯");
        }
    }

    private Entry get(Long chatId, Long entryId) {
        // 帶 chatId 一起查，避免在 A 群組改到 B 群組的資料
        return entries.findByIdAndChatIdAndDeletedFalse(entryId, chatId)
                .orElseThrow(() -> new BotException("找不到編號 #" + entryId + " 的項目（可能已刪除或不屬於這個群組）"));
    }
}
