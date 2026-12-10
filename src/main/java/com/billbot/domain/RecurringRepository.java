package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RecurringRepository extends JpaRepository<Recurring, Long> {

    List<Recurring> findByChatIdAndDeletedFalseOrderByIdAsc(Long chatId);

    Optional<Recurring> findByIdAndChatIdAndDeletedFalse(Long id, Long chatId);
}
