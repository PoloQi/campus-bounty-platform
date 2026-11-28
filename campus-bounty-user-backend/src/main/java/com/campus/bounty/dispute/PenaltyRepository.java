package com.campus.bounty.dispute;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface PenaltyRepository extends JpaRepository<Penalty, Long> {
    List<Penalty> findByVerdictIdOrderByIdAsc(Long verdictId);

    List<Penalty> findByUserIdOrderByIdDesc(Long userId);

    List<Penalty> findByCaseIdOrderByIdAsc(Long caseId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Penalty p where p.id = :id")
    Optional<Penalty> findByIdForUpdate(@Param("id") Long id);

    Page<Penalty> findByRecoverStatus(String recoverStatus, Pageable pageable);

    /** 同裁决单：追偿也要先锁订单，不能靠预读实体拿 orderId */
    @Query("select p.orderId from Penalty p where p.id = :id")
    Optional<Long> findOrderIdById(@Param("id") Long id);

    Page<Penalty> findByRecoverStatusAndType(String recoverStatus, String type, Pageable pageable);

    Page<Penalty> findByType(String type, Pageable pageable);

    /** 对账用：已追回金额不得为负，也不得超过应追偿额 */
    @Query("""
            select count(p) from Penalty p
            where p.recoveredAmount < 0 or (p.amount is not null and p.recoveredAmount > p.amount)
            """)
    long countBrokenRecovered();
}
