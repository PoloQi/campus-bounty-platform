package com.campus.bounty.trade.dto;

import lombok.Data;

/**
 * 购买服务的请求体。
 *
 * <p>{@code slotId} 必填（为空时后端明确拒绝「请选择可预约的时段」）。
 * 为什么不做成查询参数：档期是这笔交易的实质内容之一——买的是「哪两个小时」，
 * 不是「这个服务随便什么时候」。塞进 URL 会让人误以为它是个可选筛选。
 */
@Data
public class ServiceBuyReq {
    private Long slotId;
}
