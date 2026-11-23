package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.ReasonCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** 管理员签发裁决单的入参。金额之和必须等于订单金额，由服务层校验 */
public record VerdictReq(
        BigDecimal releaseAmount,
        BigDecimal refundAmount,
        ReasonCode reasonCode,
        @NotBlank(message = "裁决理由不能为空") @Size(max = 500, message = "裁决理由不超过 500 字") String comment) {
}
