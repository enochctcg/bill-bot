package com.billbot.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MemberRepository extends JpaRepository<Member, Long> {
    Optional<Member> findByChatIdAndUserId(Long chatId, Long userId);

    Optional<Member> findFirstByChatIdAndUsernameLower(Long chatId, String usernameLower);
}
