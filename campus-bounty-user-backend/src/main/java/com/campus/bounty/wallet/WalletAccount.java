package com.campus.bounty.wallet;

/**
 * 钱包的两个账户。
 *
 * <p>改造前流水只有一个维度，冻结/解冻/结算都被记成"余额变动"，
 * 导致冻结账户完全没有留痕，事后无法回答"这笔钱什么时候被冻结、又被谁放走"。
 * 拆成两个账户后，每一条资金动作都记两条腿（复式记账的最小实现）：
 * AVAILABLE 的累计值应恒等于 {@code wallet.balance}，
 * FROZEN 的累计值应恒等于 {@code wallet.frozen}。
 */
public enum WalletAccount {
    /** 可用余额 */
    AVAILABLE,
    /** 冻结余额（托管在订单上的钱） */
    FROZEN
}
