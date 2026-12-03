package com.campus.bounty.provider;

/**
 * 服务者资格状态。
 *
 * <p>「无记录」与 {@link #REJECTED} 是两件事：前者表示从未申请，后者表示申请过且被驳回。
 * 合并成一个状态，用户就分不清「我还没申请」和「我被拒了」——前者该引导他去申请，
 * 后者该告诉他改什么再重来。
 */
public enum ServiceProviderStatus {
    /** 已提交，待管理员审核 */
    PENDING,
    /** 认证通过，可发布服务 */
    APPROVED,
    /** 审核驳回，可整改后重新申请 */
    REJECTED,
    /** 管理员暂停资格，在架服务同时下架 */
    SUSPENDED
}
