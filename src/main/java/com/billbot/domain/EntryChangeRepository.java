package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EntryChangeRepository extends JpaRepository<EntryChange, Long> {
    List<EntryChange> findByEntryIdOrderByIdAsc(Long entryId);
}
