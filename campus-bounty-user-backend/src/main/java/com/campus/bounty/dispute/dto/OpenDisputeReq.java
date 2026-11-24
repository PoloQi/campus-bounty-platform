package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ReasonCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 发起争议。S5 起必须声明损害程度：判责规则是 reason × damage × party 三维查表，
 * 少一维就查不到，只能靠管理员拍脑袋——那等于把 S5 的判责体系整个绕过。
 *
 * <p>刻意不提供「默认 MODERATE」的兼容构造器：默认值等于替用户编了一个事实，
 * 而损害程度直接决定退款比例，编错了钱就退错了。
 */
public record OpenDisputeReq(
        CaseType caseType,
        @NotNull(message = "请选择争议事由") ReasonCode reasonCode,
        @NotNull(message = "请选择损害程度") DamageLevel damageLevel,
        @NotBlank(message = "请说明争议事实") @Size(max = 500, message = "争议说明不超过 500 字") String reason) {
}
