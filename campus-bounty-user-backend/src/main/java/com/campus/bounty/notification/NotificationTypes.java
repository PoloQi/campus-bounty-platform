package com.campus.bounty.notification;

/**
 * 通知类型常量。
 *
 * <p>现有通知类型多为调用点字符串字面量；新类型至少集中在这里，
 * 避免同一条业务在不同调用点拼出不同拼写。
 */
public final class NotificationTypes {
    /** 定向邀请：refId 指向 post，而不是 order——被邀请人此时还不是订单参与方 */
    public static final String BOUNTY_INVITE = "BOUNTY_INVITE";

    /**
     * 评审邀请：refId 指向 case。
     *
     * <p>与「派单」区分开——收到邀请不代表有席位，也不产生任何信用后果，
     * 所以它不能复用 {@code APPEAL_*} 那类「有事发生」的语义。
     */
    public static final String JURY_INVITE = "JURY_INVITE";

    /** 新单订阅命中：refId 指向 post，点进去就是刚发的那一单 */
    public static final String BOUNTY_MATCH = "BOUNTY_MATCH";

    /** 超过当日单推上限后的合并汇总：refId 为 null，点进去是大厅 */
    public static final String BOUNTY_MATCH_DIGEST = "BOUNTY_MATCH_DIGEST";

    /** 邀请被拒绝 / 过期 / 撤回：三者文案不同，不能合并成一个「邀请结束」 */
    public static final String INVITE_REJECTED = "INVITE_REJECTED";
    public static final String INVITE_EXPIRED = "INVITE_EXPIRED";
    public static final String INVITE_WITHDRAWN = "INVITE_WITHDRAWN";

    /**
     * 社区互动。
     *
     * <p>三者 refId 都指向 post：用户点通知是想看那条帖子，而不是看「谁赞了我」这个抽象事件。
     *
     * <p>POST_LIKE 按天去重——点赞是最轻的动作，也是唯一会被反复切换的
     * （赞 → 取消 → 再赞），不去重的话作者一天能收到七八条同一人的同一条通知。
     */
    public static final String POST_LIKE = "POST_LIKE";
    public static final String POST_COMMENT = "POST_COMMENT";
    public static final String POST_REPLY = "POST_REPLY";

    /**
     * 服务者认证的四种去向。
     *
     * <p>refId 指向 t_service_provider：用户点通知是去看「我的申请怎么了」，
     * 而不是回大厅。驳回与暂停必须带审核意见，所以两者文案不同、不能合并。
     */
    public static final String PROVIDER_APPROVED = "PROVIDER_APPROVED";
    public static final String PROVIDER_REJECTED = "PROVIDER_REJECTED";
    public static final String PROVIDER_SUSPENDED = "PROVIDER_SUSPENDED";
    public static final String PROVIDER_REINSTATED = "PROVIDER_REINSTATED";

    private NotificationTypes() {
    }
}