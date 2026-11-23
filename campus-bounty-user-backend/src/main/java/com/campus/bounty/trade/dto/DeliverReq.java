package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.DeliveryMode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record DeliverReq(
        DeliveryMode mode,
        @NotBlank(message = "交付说明不能为空") @Size(max = 500, message = "交付说明最多 500 字") String note,
        List<String> images,
        List<String> files) {
}
