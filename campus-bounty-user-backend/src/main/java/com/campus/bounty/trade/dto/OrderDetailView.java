package com.campus.bounty.trade.dto;

import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.trade.RefundClaim;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import lombok.Data;

import java.math.BigDecimal;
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
    /**
     * 最近一张退款/售后协商单。
     *
     * <p>随订单一起下发而不是让前端再请求一次：订单页第一屏就要决定显示
     * 「申请退款」还是「等待对方答复」，多一次往返就多一次状态错位的机会。
     */
    private RefundClaim refundClaim;
    /** 此刻取消要付的违约金，0 表示免费取消；与服务端真正扣款同源 */
    private BigDecimal cancelPenaltyEstimate = BigDecimal.ZERO;
    /**
     * 这笔服务订单约的是哪个时段。悬赏订单为 null。
     *
     * <p>随订单一并下发：买卖双方在订单页第一眼要确认的就是「我们约的是哪两个小时」，
     * 这比订单号更常被用来对齐。
     */
    private SlotView slot;

    public OrderDetailView(TradeOrder order, TradePost post) {
        this(order, post, null);
    }

    public OrderDetailView(TradeOrder order, TradePost post, DeliveryView delivery) {
        this.order = order;
        this.post = post;
        this.delivery = delivery;
    }
}
