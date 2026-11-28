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

    private NotificationTypes() {
    }
}