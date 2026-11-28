package com.campus.bounty.support;

import com.campus.bounty.trade.dto.DeliverReq;

import java.util.List;

/**
 * 交付凭证夹具。PB-44 之后"无凭证不可交付"，测试不能再裸调交付，
 * 统一从这里取，避免每个用例重复拼同样的 DTO。
 */
public final class DeliveryFixtures {
    private DeliveryFixtures() {
    }

    public static DeliverReq online() {
        return online("已按要求完成，附过程截图");
    }

    public static DeliverReq online(String note) {
        return new DeliverReq(note, List.of("/uploads/proof-1.png"));
    }
}
