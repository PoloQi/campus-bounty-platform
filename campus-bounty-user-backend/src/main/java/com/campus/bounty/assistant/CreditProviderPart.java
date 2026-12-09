package com.campus.bounty.assistant;

/**
 * {@link AssistantContextModule#CREDIT_PROVIDER} 的两个片段。
 *
 * <p>问「我的信用分」要读信用，问「我能开店吗」要读店铺资格，两者共用一次意图命中，
 * 但读的数据完全不同——合成一个模块只是为了不占两个模块配额。
 */
public enum CreditProviderPart {
    /** 口碑分、履约分、完成单量、达人门槛 */
    CREDIT,
    /** 服务者申请状态、审核意见、初筛缺口 */
    PROVIDER
}
