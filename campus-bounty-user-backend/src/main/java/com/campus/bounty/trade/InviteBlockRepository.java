package com.campus.bounty.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface InviteBlockRepository extends JpaRepository<InviteBlock, Long> {
    boolean existsByInviteeIdAndPublisherId(Long inviteeId, Long publisherId);

    Optional<InviteBlock> findByInviteeIdAndPublisherId(Long inviteeId, Long publisherId);
}
