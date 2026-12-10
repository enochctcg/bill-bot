package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface EntryRepository extends JpaRepository<Entry, Long> {

    List<Entry> findByChatIdAndOwnerIdAndDeletedFalseOrderByIdAsc(Long chatId, Long ownerId);

    List<Entry> findByChatIdAndPaidAndDeletedFalseOrderByIdAsc(Long chatId, boolean paid);

    List<Entry> findByChatIdAndBillingMonthAndDeletedFalseOrderByIdAsc(Long chatId, java.time.LocalDate billingMonth);

    Optional<Entry> findFirstByChatIdAndNoteAndDeletedFalseOrderByIdDesc(Long chatId, String note);

    /** 群組裡最常用的項目名稱：[note, count]。 */
    @Query("select e.note, count(e) from Entry e where e.chatId = ?1 and e.note is not null and e.deleted = false group by e.note order by count(e) desc, max(e.id) desc")
    List<Object[]> frequentNotes(Long chatId, org.springframework.data.domain.Pageable page);

    Optional<Entry> findByIdAndChatIdAndDeletedFalse(Long id, Long chatId);

    /** 某張信用卡還沒轉帳的帳單。 */
    List<Entry> findByCardIdAndPaidFalseAndDeletedFalse(Long cardId);

    /** 週期性支出某個月是否產生過項目（含已刪除，刪掉的不再補）。 */
    boolean existsByRecurringIdAndBillingMonth(Long recurringId, java.time.LocalDate billingMonth);

    /** 週期性支出產生、還沒轉帳的項目。 */
    List<Entry> findByRecurringIdAndPaidFalseAndDeletedFalse(Long recurringId);

    /** 某張信用卡所有的帳單。 */
    List<Entry> findByCardIdAndDeletedFalse(Long cardId);

    /** 某張信用卡某期自動產生的帳單。 */
    Optional<Entry> findFirstByCardIdAndBillingMonthAndDeletedFalse(Long cardId, java.time.LocalDate billingMonth);

    @Query("select coalesce(sum(e.amount), 0) from Entry e where e.chatId = ?1 and e.ownerId = ?2 and e.deleted = false")
    BigDecimal sumByOwner(Long chatId, Long ownerId);

    @Query("select coalesce(sum(e.amount), 0) from Entry e where e.chatId = ?1 and e.ownerId = ?2 and e.paid = ?3 and e.deleted = false")
    BigDecimal sumByOwnerAndPaid(Long chatId, Long ownerId, boolean paid);

    /** 每人每種轉帳狀態的合計：[ownerId, paid, sum]。 */
    @Query("select e.ownerId, e.paid, sum(e.amount) from Entry e where e.chatId = ?1 and e.deleted = false group by e.ownerId, e.paid")
    List<Object[]> sumGroupByOwnerAndPaid(Long chatId);
}
