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
            + "and (:kw is null or p.title like %:kw%) and p.invitedSellerId is null order by p.id desc")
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

    @Query("select p.title from TradePost p where p.type = :type and p.status = :status "
            + "and p.invitedSellerId is null "
            + "and (p.deadline is null or p.deadline > :now) order by p.id desc")
    List<String> findTitles(@Param("type") PostType type, @Param("status") PostStatus status,
                            @Param("now") LocalDateTime now, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from TradePost p where p.id = :id")
    Optional<TradePost> findByIdForUpdate(@Param("id") Long id);

    Optional<TradePost> findByIdAndStatus(Long id, PostStatus status);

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
}
