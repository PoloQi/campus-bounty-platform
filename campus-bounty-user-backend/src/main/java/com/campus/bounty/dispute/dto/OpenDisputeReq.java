package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.ReasonCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record OpenDisputeReq(
        CaseType caseType,
        @NotNull(message = "请选择争议事由") ReasonCode reasonCode,
        @NotBlank(message = "请说明争议事实") @Size(max = 500, message = "争议说明不超过 500 字") String reason) {
}
