package com.campus.bounty.assistant;

/**
 * 可预取的只读数据模块。
 *
 * <p>只有三个：再多就得考虑「一次提问读五个模块」的成本，而共享库只有两个连接。
 */
public enum AssistantContextModule {
    /** 钱包余额与最近流水 */
    WALLET,
    /** 信用（口碑/履约/达人差距）与服务者店铺资格，内部再分片段 */
    CREDIT_PROVIDER,
    /** 退款/售后协商与争议案件 */
    REFUND_DISPUTE
}
