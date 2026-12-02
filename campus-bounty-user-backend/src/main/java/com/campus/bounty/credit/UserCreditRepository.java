package com.campus.bounty.credit;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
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

    /**
     * 月初重置的待处理名单：所属月份不是目标月的人。
     * 只取 id，因为重置是逐用户一个短事务，把整行读进上下文再改反而会引入
     * 「快照值来自旧读」的覆盖风险。
     */
    @Query("select c.userId from UserCredit c where c.pointMonth <> :month order by c.userId")
    List<Long> findUserIdsPendingReset(@Param("month") String month, Pageable pageable);

    /** 重算前批量取当前值，用来判断「到底变没变」，常态夜间任务应几乎不写库 */
    List<UserCredit> findByUserIdIn(Collection<Long> userIds);

    /**
     * 悬赏达人榜：口碑分优先，完成单量作门槛与次级排序。
     *
     * <p>有效评价门槛由调用方传入 {@code app.credit.taker-min-reviews}，与信用页展示用的
     * {@code minSample} 解耦：榜单需要较低曝光门槛，因此榜上可能有人 {@code reviewCount < minSample}，
     * 其信用页仍显示「暂无评分」，而榜单沿用同一算分值（可能接近先验 4.00）。
     * 负履约分等价于 BLOCKED，不入榜。
     *
     * <p>{@code category} 非空时只保留「至少完成过一单该分类」的人。
     * 用 exists 而不是 join + distinct：后者会把同一人的多单折成多行，
     * 再靠 distinct 去重，排序与分页都会跟着抖动。
     */
    @Query("""
            select new com.campus.bounty.credit.TakerRow(
              c.userId, u.nickname, u.avatar, c.creditScore,
              c.ordersCompleted, c.ontimeRate, c.fulfilPoints)
            from UserCredit c, User u
            where u.id = c.userId
              and u.status = 'ACTIVE'
              and u.role = 'STUDENT'
              and c.reviewCount >= :minReviews
              and c.ordersCompleted >= :minOrders
              and c.fulfilPoints >= 0
              and (:category is null or exists (
                    select o.id from com.campus.bounty.trade.TradeOrder o,
                                    com.campus.bounty.trade.TradePost p
                    where o.postId = p.id and o.sellerId = c.userId
                      and p.category = :category
                      and o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                                       com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                       com.campus.bounty.trade.OrderStatus.REFUNDED)))
            order by c.creditScore desc, c.ordersCompleted desc, c.userId asc
            """)
    List<TakerRow> findTakerBoard(@Param("minReviews") int minReviews,
                                  @Param("minOrders") int minOrders,
                                  @Param("category") String category,
                                  Pageable pageable);

    long countByFulfilPointsGreaterThanEqual(BigDecimal floor);

    long countByFulfilPointsBetween(BigDecimal floor, BigDecimal ceiling);

    long countByFulfilPointsLessThan(BigDecimal floor);

    /**
     * 信用快照的最后更新时间。
     *
     * <p>大厅翻页用它做「档位是否真的变了」的判据：排序键含履约档位，
     * 档位在翻页途中变化就会重复或漏项；与其静默给出错的结果，不如让前端回第一页。
     */
    @Query("select max(c.updatedAt) from UserCredit c")
    LocalDateTime maxUpdatedAt();

    /** 只更新口碑分相关列。
     *
     * <p>不能用实体 save()：那会把读表那一刻的 fulfil_points 一并写回去，
     * 而夜间重算与「刚判完责扣了履约分」完全可能并发——
     * 结果就是把一个真实的扣分记录覆盖没了，且没有任何报错。
     */
    @Modifying
    @Query("""
            update UserCredit c
            set c.creditScore = :creditScore, c.reviewCount = :reviewCount,
                c.ordersCompleted = :ordersCompleted, c.ontimeRate = :ontimeRate,
                c.disputeRate = :disputeRate, c.updatedAt = :updatedAt
            where c.userId = :userId
            """)
    int updateRepute(@Param("userId") Long userId,
                     @Param("creditScore") BigDecimal creditScore,
                     @Param("reviewCount") int reviewCount,
                     @Param("ordersCompleted") int ordersCompleted,
                     @Param("ontimeRate") BigDecimal ontimeRate,
                     @Param("disputeRate") BigDecimal disputeRate,
                     @Param("updatedAt") LocalDateTime updatedAt);
}
