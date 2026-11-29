package com.campus.bounty.subscription;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface BountySubscriptionRepository extends JpaRepository<BountySubscription, Long> {
    List<BountySubscription> findByUserIdOrderByIdDesc(Long userId);

    List<BountySubscription> findByEnabledTrue();

    long countByUserId(Long userId);

    Optional<BountySubscription> findByIdAndUserId(Long id, Long userId);
}
