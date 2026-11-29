package com.campus.bounty.subscription;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface SubscriptionDigestRepository extends JpaRepository<SubscriptionDigest, Long> {
    Optional<SubscriptionDigest> findByUserIdAndDigestDate(Long userId, LocalDate digestDate);
}
