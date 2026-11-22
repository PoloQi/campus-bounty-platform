package com.campus.bounty.wallet;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, Long> {
    Optional<PaymentOrder> findByOrderNo(String orderNo);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentOrder p where p.orderNo = :orderNo")
    Optional<PaymentOrder> lockByOrderNo(@Param("orderNo") String orderNo);

    Optional<PaymentOrder> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    List<PaymentOrder> findByUserIdOrderByIdDesc(Long userId);

    /**
     * 当日已入账金额，用于单日限额校验。只统计 PAID，失败/关闭的单不占额度。
     */
    @Query("""
            select coalesce(sum(p.amount), 0) from PaymentOrder p
            where p.userId = :userId and p.status = :status and p.paidAt >= :from
            """)
    BigDecimal sumPaidSince(@Param("userId") Long userId,
                            @Param("status") PaymentStatus status,
                            @Param("from") LocalDateTime from);

    List<PaymentOrder> findByStatusAndExpireAtBefore(PaymentStatus status, LocalDateTime time);
}
