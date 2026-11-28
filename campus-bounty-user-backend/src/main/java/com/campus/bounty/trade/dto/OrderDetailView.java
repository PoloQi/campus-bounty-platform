package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class OrderDetailView {
    private TradeOrder order;
    private TradePost post;
    /** 交付凭证，未交付时为 null */
    private DeliveryView delivery;
    /**
     * 评价窗口截止。下发绝对时间而不是「还能不能评」的布尔值：
     * 前端要显示倒计时，且服务端仍会再判一次，客户端时钟不可信。
     * null 表示该订单没有可信起点，不设限。
     */
    private LocalDateTime reviewDeadline;

    public OrderDetailView(TradeOrder order, TradePost post) {
        this(order, post, null);
    }

    public OrderDetailView(TradeOrder order, TradePost post, DeliveryView delivery) {
        this.order = order;
        this.post = post;
        this.delivery = delivery;
    }
}
