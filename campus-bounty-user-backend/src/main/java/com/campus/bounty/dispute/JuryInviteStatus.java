package com.campus.bounty.dispute;

/**
 * 评审邀请的四种去向。
 *
 * <p>只有 {@code PENDING} 有后续动作：被接受不会改这里——真正参评由
 * {@link JuryTask} 记录，邀请只是「发过、还没被拒」的凭据。
 */
public enum JuryInviteStatus {
    /** 已发出，等待回应 */
    PENDING,
    /** 案件提前结案或升级，邀请作废 */
    CANCELLED
}
