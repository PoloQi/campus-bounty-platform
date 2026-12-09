package com.campus.bounty.trade.dto;

import lombok.Data;

/**
 * 购买服务的请求体。
 *
 * <p>{@code slotId} 是预约类服务的必填项（为空时后端明确拒绝「请选择可预约的时段」）；
 * 一口价直购与按件计价不需要档期，传 null。
 * 为什么不做成查询参数：档期是这笔交易的实质内容之一——买的是「哪两个小时」，
 * 不是「这个服务随便什么时候」。塞进 URL 会让人误以为它是个可选筛选。
 */
@Data
public class ServiceBuyReq {
    private Long slotId;

    /**
     * 按件计价时买几件；其余成交方式忽略该字段。
     *
     * <p>不填按 1 件处理：老客户端只认识 slotId，不能因为缺一个新字段就让它们下不了单。
     */
    private Integer itemCount;
}
