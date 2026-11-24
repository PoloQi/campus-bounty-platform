package com.campus.bounty.dispute;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface JurorStatRepository extends JpaRepository<JurorStat, Long> {
    Optional<JurorStat> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from JurorStat s where s.userId = :userId")
    Optional<JurorStat> findByUserIdForUpdate(@Param("userId") Long userId);

    @Query("""
            select count(o.id) from com.campus.bounty.trade.TradeOrder o
            where o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                               com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                               com.campus.bounty.trade.OrderStatus.REFUNDED)
              and (o.buyerId = :userId or o.sellerId = :userId)
            """)
    long countCompletedOrders(@Param("userId") Long userId);
}
