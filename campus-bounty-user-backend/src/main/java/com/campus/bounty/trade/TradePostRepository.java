package com.campus.bounty.trade;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TradePostRepository extends JpaRepository<TradePost, Long> {
    @Query("select p from TradePost p where p.status = com.campus.bounty.trade.PostStatus.OPEN "
            + "and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now) "
            + "and (:type is null or p.type = :type) "
            + "and (:category is null or p.category = :category) "
            + "and (:kw is null or p.title like %:kw%) and p.invitedSellerId is null "
            + TradePostQueries.APPROVED_SERVICE_VISIBLE
            + "order by p.id desc")
    List<TradePost> search(@Param("type") PostType type, @Param("category") String category,
                           @Param("kw") String keyword, @Param("now") LocalDateTime now);

    default List<TradePost> search(PostType type, String category, String keyword) {
        return search(type, category, keyword, BountyDeadline.now());
    }

    /**
     * 大厅按履约分<b>分档</b>排序。
     *
     * <p>规划文档写的是「+15% / −20% / −50% 权重」，但现状的基础序是 {@code p.id desc}——
     * 百分比乘在一个倒序整数上没有语义，要实现就得先自己发明一套新鲜度分值，
     * 那属于另设计一套排序，而不是实现文档。所以落到「四档前置、档内仍按时间倒序」：
     * 可解释（我 12 分所以我在第一档）、分页稳定、且不破坏「新单优先」的直觉。
     *
     * <p>{@code hideBlocked} 只影响是否展示负分用户的挂单——<b>不展示不等于不存在</b>，
     * 拿到链接仍能打开，否则等于未经程序的封号。
     *
     * <p>排序键 (档, id desc) 是全序且确定的，档位每天夜里才变一次。若将来给大厅加分页，
     * 必须改成 keyset（{@code where tier < :t or (tier = :t and id < :id)}），
     * 用 offset 翻页会在档位变化时出现重复与漏项。
     */
    @Query("""
            select p from TradePost p
            left join UserCredit c on c.userId = p.publisherId
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and (:type is null or p.type = :type)
              and (:category is null or p.category = :category)
              and (:kw is null or p.title like %:kw%)
              and p.invitedSellerId is null
              and (:hideBlocked = false or c.fulfilPoints is null or c.fulfilPoints >= 0)
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            order by case
                       when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                       when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                       when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                       else 3
                     end asc, p.id desc
            """)
    List<TradePost> searchRanked(@Param("type") PostType type, @Param("category") String category,
                                 @Param("kw") String keyword, @Param("now") LocalDateTime now,
                                 @Param("hideBlocked") boolean hideBlocked);

    @Query("select p.title as title from TradePost p where p.type = :type and p.status = :status "
            + "and p.invitedSellerId is null "
            + "and (p.deadline is null or p.deadline > :now) order by p.id desc")
    List<String> findTitles(@Param("type") PostType type, @Param("status") PostStatus status,
                            @Param("now") LocalDateTime now, Pageable page);

    /** 游客首页展示用的悬赏摘要：标题 + 赏金 + 截止时间，均来自可公开字段。 */
    @Query("select p.title as title, p.price as price, p.deadline as deadline from TradePost p "
            + "where p.type = :type and p.status = :status "
            + "and p.invitedSellerId is null "
            + "and (p.deadline is null or p.deadline > :now) order by p.id desc")
    List<com.campus.bounty.trade.dto.PublicBountyView> findOpenBounties(@Param("type") PostType type,
                            @Param("status") PostStatus status,
                            @Param("now") LocalDateTime now, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from TradePost p where p.id = :id")
    Optional<TradePost> findByIdForUpdate(@Param("id") Long id);

    Optional<TradePost> findByIdAndStatus(Long id, PostStatus status);

    /**
     * 只读类型标量，不把帖子实体装进持久化上下文。
     *
     * <p>修改交易帖需要先知道类型才能决定加锁顺序：悬赏必须先锁订单再锁帖子。
     * 若先用 {@code findById} 读实体，Hibernate 在随后执行
     * {@code findByIdForUpdate} 时只加锁、不刷新已托管实体，
     * 校验拿到的仍是加锁前的旧状态（例如刚被接单的帖子仍显示 OPEN）。
     */
    @Query("select p.type from TradePost p where p.id = :id")
    Optional<PostType> findTypeById(@Param("id") Long id);

    Optional<TradePost> findByPublisherIdAndPublishRequestId(Long publisherId, String publishRequestId);

    List<TradePost> findByPublisherIdOrderByIdDesc(Long publisherId);

    /** 我收到的定向邀请，最新优先 */
    List<TradePost> findByInvitedSellerIdOrderByIdDesc(Long invitedSellerId);

    /** 定向邀请帖的发布者与受邀人（双向）。接单前订单尚未建立，只能靠帖子判断关联。 */
    @Query("""
            select count(p.id) from TradePost p
            where (p.publisherId = :first and p.invitedSellerId = :second)
               or (p.publisherId = :second and p.invitedSellerId = :first)
            """)
    long countBetweenPublisherAndInvitee(@Param("first") Long first, @Param("second") Long second);

    // ---------------------------------------------------------------- S7 大厅分页

    /** 首屏快照的上界：翻页期间新发的帖子不挤进后续页 */
    @Query("select coalesce(max(p.id), 0) from TradePost p")
    long maxPostId();

    /**
     * 按履约档位 + id 的 keyset 分页。
     *
     * <p>排序键与 {@link #searchRanked} 完全相同，只是把「第几行」换成「上一行是谁」。
     * 条件里的 CASE 重复三次是刻意的：JPQL 不能引用 select 别名，抽成子查询反而
     * 会让优化器放弃 (status, id) 索引。三处必须同步修改。
     */
    @Query("""
            select p from TradePost p
            left join com.campus.bounty.credit.UserCredit c on c.userId = p.publisherId
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and (:type is null or p.type = :type)
              and (:category is null or p.category = :category)
              and (:kwPattern is null or p.title like :kwPattern escape '!')
              and (:minPrice is null or p.price >= :minPrice)
              and (:maxPrice is null or p.price <= :maxPrice)
              and p.invitedSellerId is null
              and (:hideBlocked = false or c.fulfilPoints is null or c.fulfilPoints >= 0)
              and p.id <= :snapshotMaxId
              and (:cursorId < 0
                   or case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                           when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                           when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                           else 3 end > :cursorTier
                   or (case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                            when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                            when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                            else 3 end = :cursorTier and p.id < :cursorId))
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            order by case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                          when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                          when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                          else 3 end asc, p.id desc
            """)
    List<TradePost> searchRankedPage(@Param("type") PostType type,
                                     @Param("category") String category,
                                     @Param("kwPattern") String kwPattern,
                                     @Param("minPrice") java.math.BigDecimal minPrice,
                                     @Param("maxPrice") java.math.BigDecimal maxPrice,
                                     @Param("now") LocalDateTime now,
                                     @Param("hideBlocked") boolean hideBlocked,
                                     @Param("snapshotMaxId") long snapshotMaxId,
                                     @Param("cursorTier") int cursorTier,
                                     @Param("cursorId") long cursorId,
                                     Pageable pageable);

    /**
     * 纯时间倒序的 keyset 分页。
     *
     * <p>不隐藏负履约分：{@code sort=time} 的语义是「按时间看全部」，
     * 与 rank 的曝光策略是两件事，混在一起会让「退路」失效。
     */
    @Query("""
            select p from TradePost p
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and (:type is null or p.type = :type)
              and (:category is null or p.category = :category)
              and (:kwPattern is null or p.title like :kwPattern escape '!')
              and (:minPrice is null or p.price >= :minPrice)
              and (:maxPrice is null or p.price <= :maxPrice)
              and p.invitedSellerId is null
              and p.id <= :snapshotMaxId
              and (:cursorId < 0 or p.id < :cursorId)
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            order by p.id desc
            """)
    List<TradePost> searchTimePage(@Param("type") PostType type,
                                   @Param("category") String category,
                                   @Param("kwPattern") String kwPattern,
                                   @Param("minPrice") java.math.BigDecimal minPrice,
                                   @Param("maxPrice") java.math.BigDecimal maxPrice,
                                   @Param("now") LocalDateTime now,
                                   @Param("snapshotMaxId") long snapshotMaxId,
                                   @Param("cursorId") long cursorId,
                                   Pageable pageable);

    /**
     * 分类计数。可见口径必须与 rank 大厅一致（定向帖不进、负履约分不展示），
     * 否则会出现「分类写着 3 条，点进去只有 2 条」。
     */
    @Query("""
            select new com.campus.bounty.trade.dto.HallFacetView(p.category, count(p.id))
            from TradePost p
            left join com.campus.bounty.credit.UserCredit c on c.userId = p.publisherId
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and (:type is null or p.type = :type)
              and (:kwPattern is null or p.title like :kwPattern escape '!')
              and (:minPrice is null or p.price >= :minPrice)
              and (:maxPrice is null or p.price <= :maxPrice)
              and p.invitedSellerId is null
              and (c.fulfilPoints is null or c.fulfilPoints >= 0)
              and p.id <= :snapshotMaxId
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            group by p.category
            order by count(p.id) desc, p.category asc
            """)
    List<com.campus.bounty.trade.dto.HallFacetView> facets(@Param("type") PostType type,
                                                          @Param("kwPattern") String kwPattern,
                                                          @Param("minPrice") java.math.BigDecimal minPrice,
                                                          @Param("maxPrice") java.math.BigDecimal maxPrice,
                                                          @Param("now") LocalDateTime now,
                                                          @Param("snapshotMaxId") long snapshotMaxId);

    // ---------------------------------------------------------------- S7 搜索下沉

    /** 交易帖搜索（相关度序）：标题命中优先于描述命中 */
    @Query("""
            select new com.campus.bounty.search.dto.TradePostHit(p,
              case when p.title like :kw escape '!' then 0 else 1 end)
            from TradePost p
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and p.invitedSellerId is null
              and (p.title like :kw escape '!' or p.description like :kw escape '!')
              and (:afterId < 0
                   or case when p.title like :kw escape '!' then 0 else 1 end > :afterRank
                   or (case when p.title like :kw escape '!' then 0 else 1 end = :afterRank
                       and p.id < :afterId))
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            order by case when p.title like :kw escape '!' then 0 else 1 end asc, p.id desc
            """)
    List<com.campus.bounty.search.dto.TradePostHit> searchRelevance(@Param("kw") String kwPattern,
                                                                    @Param("now") LocalDateTime now,
                                                                    @Param("afterRank") int afterRank,
                                                                    @Param("afterId") long afterId,
                                                                    Pageable pageable);

    /** 交易帖搜索（时间序） */
    @Query("""
            select p from TradePost p
            where p.status = com.campus.bounty.trade.PostStatus.OPEN
              and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
              and p.invitedSellerId is null
              and (p.title like :kw escape '!' or p.description like :kw escape '!')
              and (:afterId < 0 or p.id < :afterId)
            """ + TradePostQueries.APPROVED_SERVICE_VISIBLE + """
            order by p.id desc
            """)
    List<TradePost> searchRecent(@Param("kw") String kwPattern,
                                 @Param("now") LocalDateTime now,
                                 @Param("afterId") long afterId,
                                 Pageable pageable);

    // ---------------------------------------------------------------- S7 邀请状态机

    /** 已到期但仍挂着 PENDING 的邀请：调度器逐条转短事务处理 */
    @Query("""
            select p.id from TradePost p
            where p.inviteStatus = com.campus.bounty.trade.InviteStatus.PENDING
              and p.inviteExpireAt is not null and p.inviteExpireAt <= :now
            order by p.id
            """)
    List<Long> findExpiredInvitePostIds(@Param("now") LocalDateTime now, Pageable pageable);

    /**
     * 当日已创建的邀请数（含被拒/过期/撤回）。
     *
     * <p>口径必须是「创建过」而不是「仍有效」：否则「邀请—被拒—再邀请」
     * 可以无限循环，配额形同虚设。
     */
    @Query("""
            select count(p.id) from TradePost p
            where p.publisherId = :publisherId
              and p.invitedSellerId is not null
              and p.createdAt >= :since
            """)
    long countInvitesCreatedSince(@Param("publisherId") Long publisherId,
                                  @Param("since") LocalDateTime since);

    List<TradePost> findByPublisherIdAndInvitedSellerIdIsNotNullOrderByIdDesc(Long publisherId);
}
