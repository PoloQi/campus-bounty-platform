package com.campus.bounty.wallet;

/**
 * 支付渠道。S4 只有 MOCK，真实接入时新增枚举值即可，
 * 回调验签逻辑按渠道分派，不改支付单模型。
 */
public enum PaymentChannel {
    MOCK,
    ALIPAY,
    WECHAT
}
