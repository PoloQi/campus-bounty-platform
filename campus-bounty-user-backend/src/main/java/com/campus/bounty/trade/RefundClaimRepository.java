package com.campus.bounty.trade;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RefundClaimRepository extends JpaRepository<RefundClaim, Long> {
    Optional<RefundClaim> findFirstByOrderIdOrderByIdDesc(Long orderId);

    List<RefundClaim> findByOrderIdOrderByIdDesc(Long orderId);

    List<RefundClaim> findByBuyerIdOrderByIdDesc(Long buyerId);

    Optional<RefundClaim> findFirstByOrderIdAndStatusInOrderByIdDesc(Long orderId,
                                                                     Collection<RefundClaimStatus> statuses);

    @Query("select c.orderId from RefundClaim c where c.id = :id")
    Optional<Long> findOrderId(@Param("id") Long id);

    /** 所有写操作先锁订单再锁单据，与案件侧「订单 → 案件」的加锁顺序保持一致 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from RefundClaim c where c.id = :id")
    Optional<RefundClaim> findByIdForUpdate(@Param("id") Long id);

    /** 超时扫描：只捞仍在等答复的单子 */
    List<RefundClaim> findByStatusAndRespondDeadlineLessThanEqual(RefundClaimStatus status, LocalDateTime now);

    long countByOrderIdAndStatusIn(Long orderId, Collection<RefundClaimStatus> statuses);
}
