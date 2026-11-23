package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import lombok.Data;

@Data
public class OrderDetailView {
    private TradeOrder order;
    private TradePost post;
    /** 交付凭证，未交付时为 null */
    private DeliveryView delivery;

    public OrderDetailView(TradeOrder order, TradePost post) {
        this(order, post, null);
    }

    public OrderDetailView(TradeOrder order, TradePost post, DeliveryView delivery) {
        this.order = order;
        this.post = post;
        this.delivery = delivery;
    }
}
