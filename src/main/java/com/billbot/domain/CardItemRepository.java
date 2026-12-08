package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CardItemRepository extends JpaRepository<CardItem, Long> {

    List<CardItem> findByCardIdAndDeletedFalseOrderByIdAsc(Long cardId);

    Optional<CardItem> findByIdAndDeletedFalse(Long id);
}
