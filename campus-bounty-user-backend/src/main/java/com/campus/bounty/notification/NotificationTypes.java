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

    private NotificationTypes() {
    }
}