package com.campus.bounty.trade.dto;

import jakarta.validation.constraints.Size;

/** 接单者对退款申请的答复。拒绝必须写明理由，同意可以只回一句「可以」 */
public record RefundClaimReplyReq(
        @Size(max = 200, message = "答复不超过 200 字") String reply) {
}
