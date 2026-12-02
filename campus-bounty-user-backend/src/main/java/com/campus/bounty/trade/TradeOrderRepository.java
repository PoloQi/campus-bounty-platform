package com.campus.bounty.trade;

import com.campus.bounty.credit.SellerOrderRow;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TradeOrderRepository extends JpaRepository<TradeOrder, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from TradeOrder o where o.id = :id")
    Optional<TradeOrder> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            select o.id from TradeOrder o, TradePost p
            where o.postId = p.id
              and o.status = com.campus.bounty.trade.OrderStatus.PENDING and o.sellerId is null
              and p.type = com.campus.bounty.trade.PostType.BOUNTY
              and p.status = com.campus.bounty.trade.PostStatus.OPEN and p.deadline <= :now
              and p.invitedSellerId is null
              and not exists (
                  select n.id from Notification n where n.type = :notificationType
                    and n.refId = o.id and n.userId = o.buyerId and n.createdAt >= p.deadline
              )
            order by o.id
            """)
    List<Long> findDueBountyNoticeIds(@Param("now") LocalDateTime now,
                                     @Param("notificationType") String notificationType, Pageable page);

    /**
     * 一页卖家的接单统计，一条分组查询取完——信用重算不能为每人发一条 count。
     *
     * <p>取消单整条排除：没做成的交易既不该拉低准时率，也不该算进纠纷率分母。
     * disputed 用「进过争议或售后」判定，比「有人发起过申诉」诚实——
     * 后者买家点一下就算，会把恶意申诉也统计成卖家的问题。
     */
    @Query("""
            select new com.campus.bounty.credit.SellerOrderRow(
              o.sellerId,
              sum(case when o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                                         com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                         com.campus.bounty.trade.OrderStatus.REFUNDED) then 1 else 0 end),
              sum(case when o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                                         com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                         com.campus.bounty.trade.OrderStatus.REFUNDED)
                        and o.dueAt is not null then 1 else 0 end),
              sum(case when o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                                         com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                         com.campus.bounty.trade.OrderStatus.REFUNDED)
                        and o.dueAt is not null and o.confirmedAt <= o.dueAt then 1 else 0 end),
              sum(case when o.status in (com.campus.bounty.trade.OrderStatus.DISPUTED,
                                         com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                         com.campus.bounty.trade.OrderStatus.REFUNDED) then 1 else 0 end),
              count(o.id))
            from TradeOrder o
            where o.sellerId in :sellers
              and o.status <> com.campus.bounty.trade.OrderStatus.CANCELLED
            group by o.sellerId
            """)
    List<SellerOrderRow> sellerOrderStats(@Param("sellers") Collection<Long> sellers);

    /**
     * 该卖家手上还占着产能的订单数。
     *
     * <p>必须算上 DISPUTED：争议中的单子并没有了结，人还在处理它，
     * 漏算等于「一吵架就多发一个接单额度」，正好把最该限的人放开。
     */
    @Query("""
            select count(o.id) from TradeOrder o
            where o.sellerId = :sellerId and o.status in (
                com.campus.bounty.trade.OrderStatus.IN_PROGRESS,
                com.campus.bounty.trade.OrderStatus.CONFIRMING,
                com.campus.bounty.trade.OrderStatus.REFUNDING,
                com.campus.bounty.trade.OrderStatus.DISPUTED)
            """)
    long countActiveAsSeller(@Param("sellerId") Long sellerId);

    /**
     * 该用户作为<b>服务方</b>交付成功过的笔数。
     *
     * <p>不能用 {@code JurorStatRepository.countCompletedOrders}：那个口径把买家侧也算进去，
     * 而「能评价」的前提就是这笔订单已完成，于是任何评价人都至少有 1 单，
     * 拿它判「新人刷评」会得到一个永远为假的信号。
     */
    @Query("""
            select count(o.id) from TradeOrder o
            where o.sellerId = :userId and o.status in (
                com.campus.bounty.trade.OrderStatus.COMPLETED,
                com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                com.campus.bounty.trade.OrderStatus.REFUNDED)
            """)
    long countDeliveredAsSeller(@Param("userId") Long userId);

    /**
     * 达人榜的擅长分类：按接单人 + 帖子分类聚合成交单量。
     *
     * <p>状态口径必须与 {@link #sellerOrderStats} 一致（COMPLETED / AFTER_SALE / REFUNDED），
     * 否则会出现「完成 4 单入榜，擅长分类却只认 1 单」的解释裂缝。
     */
    @Query("""
            select new com.campus.bounty.credit.TakerCategoryRow(
              o.sellerId, p.category, count(o.id))
            from TradeOrder o, TradePost p
            where p.id = o.postId
              and o.sellerId in :sellerIds
              and o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                               com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                               com.campus.bounty.trade.OrderStatus.REFUNDED)
              and p.category is not null
              and p.category <> ''
            group by o.sellerId, p.category
            """)
    List<com.campus.bounty.credit.TakerCategoryRow> sellerCategoryStats(
            @Param("sellerIds") Collection<Long> sellerIds);

    /** 两人是否构成一笔订单的买卖双方（双向）。私信防骚扰用来判断「有关联」。 */
    @Query("""
            select count(o.id) from TradeOrder o
            where (o.buyerId = :first and o.sellerId = :second)
               or (o.buyerId = :second and o.sellerId = :first)
            """)
    long countBetweenBuyerAndSeller(@Param("first") Long first, @Param("second") Long second);

    // ---------------------------------------------------------------- S7 达人榜动线

    /** 近 30 天完成单量：判断「这个人最近还在接活」 */
    @Query("""
            select new com.campus.bounty.credit.SellerCountRow(o.sellerId, count(o.id))
            from TradeOrder o
            where o.sellerId in :sellerIds
              and o.confirmedAt >= :since
              and o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                               com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                               com.campus.bounty.trade.OrderStatus.REFUNDED)
            group by o.sellerId
            """)
    List<com.campus.bounty.credit.SellerCountRow> countRecentCompleted(
            @Param("sellerIds") Collection<Long> sellerIds, @Param("since") LocalDateTime since);

    /** 在途单量：接单余量 = 档位并发上限 − 在途。口径与接单闸门保持一致 */
    @Query("""
            select new com.campus.bounty.credit.SellerCountRow(o.sellerId, count(o.id))
            from TradeOrder o
            where o.sellerId in :sellerIds
              and o.status in (com.campus.bounty.trade.OrderStatus.IN_PROGRESS,
                               com.campus.bounty.trade.OrderStatus.CONFIRMING,
                               com.campus.bounty.trade.OrderStatus.REFUNDING,
                               com.campus.bounty.trade.OrderStatus.DISPUTED)
            group by o.sellerId
            """)
    List<com.campus.bounty.credit.SellerCountRow> countActiveBySeller(
            @Param("sellerIds") Collection<Long> sellerIds);

    /** 最近活跃：用「作为卖家的最近一笔订单更新时间」派生，不新增登录埋点 */
    @Query("""
            select new com.campus.bounty.credit.SellerActivityRow(o.sellerId, max(o.updatedAt))
            from TradeOrder o
            where o.sellerId in :sellerIds
            group by o.sellerId
            """)
    List<com.campus.bounty.credit.SellerActivityRow> lastActiveBySeller(
            @Param("sellerIds") Collection<Long> sellerIds);

    List<TradeOrder> findByBuyerIdOrderByIdDesc(Long buyerId);

    List<TradeOrder> findBySellerIdOrderByIdDesc(Long sellerId);

    List<TradeOrder> findByPostIdIn(Collection<Long> postIds);

    Optional<TradeOrder> findByPostIdAndBuyerIdAndPurchaseRequestId(Long postId, Long buyerId, String purchaseRequestId);

    Optional<TradeOrder> findByPostIdAndStatusNot(Long postId, OrderStatus status);

    Optional<TradeOrder> findByPostId(Long postId);

    /**
     * 修改悬赏时锁住关联订单。
     *
     * <p>悬赏只有一笔订单（服务才可能有多笔），所以这里用 Optional 而不是 List。
     * 必须先锁订单再锁帖子，与 {@code accept} 的加锁顺序一致；
     * 反过来会让「编辑」和「接单」互相等待，或让编辑把刚被接下的订单改回 PENDING。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from TradeOrder o where o.postId = :postId")
    Optional<TradeOrder> findByPostIdForUpdate(@Param("postId") Long postId);

    /**
     * 待自动放款的订单。只看 updated_at——交付时会刷新该列，
     * 所以它就是"交付时刻"的可信代理，且已有 (status, updated_at) 索引可用。
     */
    @Query("""
            select o.id from TradeOrder o
            where o.status = com.campus.bounty.trade.OrderStatus.CONFIRMING
              and o.updatedAt <= :deadline
            order by o.id
            """)
    List<Long> findAutoConfirmDueIds(@Param("deadline") LocalDateTime deadline, Pageable page);

    /**
     * 待提醒买家尽快确认的订单：已进入提醒窗口但尚未自动放款，
     * 且这一次交付之后还没提醒过。NOT EXISTS 里用交付时刻（updatedAt）作界，
     * 避免同一订单被反复提醒。
     */
    @Query("""
            select o.id from TradeOrder o
            where o.status = com.campus.bounty.trade.OrderStatus.CONFIRMING
              and o.updatedAt <= :remindFrom and o.updatedAt > :deadline
              and not exists (
                  select n.id from Notification n
                  where n.type = :notificationType and n.refId = o.id
                    and n.userId = o.buyerId and n.createdAt >= o.updatedAt
              )
            order by o.id
            """)
    List<Long> findConfirmReminderIds(@Param("remindFrom") LocalDateTime remindFrom,
                                      @Param("deadline") LocalDateTime deadline,
                                      @Param("notificationType") String notificationType,
                                      Pageable page);

    /**
     * 与当事人有过交易的全部对手方。陪审抽取时这些人必须排除——
     * 让"上次欠我一个人情"的人来评这案子，程序再规范也没人服。
     */
    @Query("""
            select distinct case when o.buyerId in :parties then o.sellerId else o.buyerId end
            from TradeOrder o
            where (o.buyerId in :parties or o.sellerId in :parties)
              and o.sellerId is not null
            """)
    List<Long> findCounterparties(@Param("parties") List<Long> parties);

    /**
     * 在途订单的托管金额合计。PENDING 也算在途——悬赏发布时就已经冻结了发布者的钱，
     * 只是还没人接单。对账时漏掉 PENDING 会凭空多出"差异"。
     */
    @Query("""
            select coalesce(sum(o.amount), 0) from TradeOrder o
            where o.status in (com.campus.bounty.trade.OrderStatus.PENDING,
                               com.campus.bounty.trade.OrderStatus.IN_PROGRESS,
                               com.campus.bounty.trade.OrderStatus.CONFIRMING,
                               com.campus.bounty.trade.OrderStatus.REFUNDING,
                               com.campus.bounty.trade.OrderStatus.DISPUTED)
            """)
    BigDecimal sumInflightAmount();
}
