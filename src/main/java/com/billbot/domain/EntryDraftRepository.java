package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;

public interface EntryDraftRepository extends JpaRepository<EntryDraft, Long> {

    @Modifying
    @Query("delete from EntryDraft d where d.updatedAt < ?1")
    int deleteStale(Instant before);
}
