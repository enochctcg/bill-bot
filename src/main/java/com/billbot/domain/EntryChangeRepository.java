package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EntryChangeRepository extends JpaRepository<EntryChange, Long> {
    List<EntryChange> findByEntryIdOrderByIdAsc(Long entryId);

    /** 最近一次變更。 */
    java.util.Optional<EntryChange> findFirstByEntryIdOrderByIdDesc(Long entryId);
}
