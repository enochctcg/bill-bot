package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BankCardRepository extends JpaRepository<BankCard, Long> {

    List<BankCard> findByChatIdAndOwnerIdAndDeletedFalseOrderByIdAsc(Long chatId, Long ownerId);

    List<BankCard> findByDeletedFalse();

    Optional<BankCard> findByIdAndChatIdAndDeletedFalse(Long id, Long chatId);
}
