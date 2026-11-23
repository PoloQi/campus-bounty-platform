package com.campus.bounty.support;

import com.campus.bounty.trade.DeliveryMode;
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
        return new DeliverReq(DeliveryMode.ONLINE, note,
                List.of("https://img.example.com/proof-1.png"), List.of());
    }

    public static DeliverReq offline() {
        return new DeliverReq(DeliveryMode.OFFLINE, "已当面送达，请核对后输入核销码",
                List.of("https://img.example.com/handover.png"), List.of());
    }
}
