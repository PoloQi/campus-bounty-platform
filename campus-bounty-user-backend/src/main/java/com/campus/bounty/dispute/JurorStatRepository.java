package com.campus.bounty.dispute;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface JurorStatRepository extends JpaRepository<JurorStat, Long> {
    Optional<JurorStat> findByUserId(Long userId);

    /**
     * 陪审候选池。S4 的入池门槛先不接 verify_status / credit_score（认证与信用分在 S5 才上线，
     * 现在全库都是 NONE / 5.00，加了过滤等于没人可抽），改用"已完成订单数"作为"真的用过平台"的证据。
     * S6 上线真实信用分后，把 credit_score >= 4.0 加回来即可。
     */
    @Query("""
            select u.id from User u
            where u.role = 'STUDENT' and u.status = 'ACTIVE'
              and (select count(o.id) from TradeOrder o
                   where o.status = com.campus.bounty.trade.OrderStatus.COMPLETED
                     and (o.buyerId = u.id or o.sellerId = u.id)) >= :minCompleted
              and not exists (select s.id from JurorStat s
                              where s.userId = u.id
                                and s.suspendedUntil is not null and s.suspendedUntil > :now)
              and u.id not in :excluded
            order by function('rand')
            """)
    List<Long> drawJurors(@Param("minCompleted") long minCompleted,
                          @Param("now") LocalDateTime now,
                          @Param("excluded") Collection<Long> excluded,
                          Pageable page);

    @Query("""
            select count(o.id) from com.campus.bounty.trade.TradeOrder o
            where o.status = com.campus.bounty.trade.OrderStatus.COMPLETED
              and (o.buyerId = :userId or o.sellerId = :userId)
            """)
    long countCompletedOrders(@Param("userId") Long userId);
}
