package com.campus.bounty.trade;

/**
 * 定向邀请的生命周期。
 *
 * <p>资金与订单状态仍以 {@code trade_order} 为准，这里只回答「这条邀请怎么了」。
 * 两者在同一事务内同步，不允许单独变更——否则会出现「帖子说待回应、订单已取消」
 * 这种谁也解释不了的组合。
 *
 * <p>{@code null} 表示公开帖：它从来没有被邀请过，不该被算成任何一种邀请状态。
 */
public enum InviteStatus {
    /** 已发出，等待被邀请人回应 */
    PENDING,
    /** 被邀请人接了单，钱仍在托管 */
    ACCEPTED,
    /** 被邀请人拒绝，已解冻 */
    REJECTED,
    /** 到期未回应，已自动解冻 */
    EXPIRED,
    /** 发布者撤回或取消，已解冻 */
    WITHDRAWN
}
