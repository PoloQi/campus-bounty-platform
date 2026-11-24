package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.ReasonCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 管理员签发裁决单的入参。金额之和必须等于订单金额，由服务层校验。
 *
 * <p>S5 起还要交代判责依据：谁担责、损害多重、依据哪条规则的第几版、什么比例。
 * 后五项整体为空时走旧的手工裁决路径（只认金额），保留给还没升级的调用方。
 */
public record VerdictReq(
        BigDecimal releaseAmount,
        BigDecimal refundAmount,
        ReasonCode reasonCode,
        @NotBlank(message = "裁决理由不能为空") @Size(max = 500, message = "裁决理由不超过 500 字") String comment,
        DamageLevel damageLevel,
        Liability liability,
        String ruleCode,
        Integer ruleVersion,
        BigDecimal ratio) {

    /** 兼容 S5 之前的调用点（测试与旧前端）：判责事实留空 */
    public VerdictReq(BigDecimal releaseAmount, BigDecimal refundAmount, ReasonCode reasonCode, String comment) {
        this(releaseAmount, refundAmount, reasonCode, comment, null, null, null, null, null);
    }

    /** 只要有一项判责事实，就走判责路径；全空视为未提供 */
    public boolean hasFacts() {
        return damageLevel != null || liability != null || ruleCode != null || ratio != null;
    }
}
