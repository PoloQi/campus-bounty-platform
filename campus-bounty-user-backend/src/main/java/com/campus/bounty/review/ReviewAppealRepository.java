package com.campus.bounty.review;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ReviewAppealRepository extends JpaRepository<ReviewAppeal, Long> {

    /**
     * 受理前必须加锁读：同一申诉被两名管理员同时点「处理」时，
     * 不加锁会让第二条评价被处置两次（第二次可能把 FOLDED 覆盖成 HIDDEN）。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from ReviewAppeal a where a.id = :id")
    Optional<ReviewAppeal> findByIdForUpdate(@Param("id") Long id);

    boolean existsByReviewIdAndApplicantId(Long reviewId, Long applicantId);

    List<ReviewAppeal> findByReviewIdOrderByIdDesc(Long reviewId);

    Page<ReviewAppeal> findByStatusOrderByIdDesc(String status, Pageable pageable);

    Page<ReviewAppeal> findAllByOrderByIdDesc(Pageable pageable);

    long countByStatus(String status);

    long countByResult(String result);
}
