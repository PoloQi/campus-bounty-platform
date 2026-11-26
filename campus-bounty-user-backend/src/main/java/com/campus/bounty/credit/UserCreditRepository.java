package com.campus.bounty.credit;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserCreditRepository extends JpaRepository<UserCredit, Long> {
    Optional<UserCredit> findByUserId(Long userId);

    /**
     * 加锁取快照。取到之后必须回读实体（见 FulfilService），
     * 否则对已在持久化上下文里的行只加锁不刷新，加减分会丢。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from UserCredit c where c.userId = :userId")
    Optional<UserCredit> findByUserIdForUpdate(@Param("userId") Long userId);

    /** 批量重算按页取用户，绝不一次 findAll：共享库只有 2 个连接 */
    @Query("select u.id from User u where u.status = 'ACTIVE' order by u.id")
    List<Long> findActiveUserIds(Pageable pageable);

    /** 只重算「有评价的人」，把夜间任务的扫描集从全体用户压到相关用户 */
    @Query("select distinct r.toUserId from Review r where r.score is not null order by r.toUserId")
    List<Long> findReviewedUserIds(Pageable pageable);

    List<UserCredit> findByPointMonth(String pointMonth);
}
