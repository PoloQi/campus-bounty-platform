package com.campus.bounty.trade.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record DeliverReq(
        @NotBlank(message = "交付说明不能为空") @Size(max = 500, message = "交付说明最多 500 字") String note,
        @NotEmpty(message = "交付必须至少提供 1 个附件") @Size(max = 9, message = "附件最多 9 项") List<String> attachments) {
}
