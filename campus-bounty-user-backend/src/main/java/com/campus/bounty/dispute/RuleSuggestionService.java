package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.RuleSuggestion;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * 判责建议。同一组事实换谁来判，都应得到同一个默认值。
 *
 * <p>查找顺序：精确（损害程度 + 违约方）→ 忽略违约方 → 忽略损害程度 → 两者都通配。
 * 匹配不到就明确报错，不替管理员编一个比例——编出来的刻度等于又回到了拍脑袋。
 */
@Service
@RequiredArgsConstructor
public class RuleSuggestionService {
    private final RuleCatalogRepository ruleRepository;
    private final DisputeCaseRepository caseRepository;
    private final TradeOrderRepository orderRepository;

    public RuleSuggestion suggest(Long caseId, DamageLevel damageLevel, RuleParty partyRole) {
        if (damageLevel == null || damageLevel == DamageLevel.ANY) {
            throw new BizException("请选择损害程度");
        }
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isActive()) {
            throw new BizException("案件已结束，不能再给出判责建议");
        }
        RuleParty role = partyRole == null ? RuleParty.ANY : partyRole;
        RuleCatalog rule = findRule(dispute.getReasonCode(), damageLevel, role)
                .orElseThrow(() -> new BizException(
                        "未找到适用于 " + dispute.getReasonCode() + " / " + damageLevel + " 的判责规则，请调整损害程度或先维护规则库"));

        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        BigDecimal refund = order.getAmount().multiply(rule.getDefaultRatio())
                .setScale(2, RoundingMode.HALF_UP);

        RuleSuggestion suggestion = new RuleSuggestion();
        suggestion.setCaseId(dispute.getId());
        suggestion.setReasonCode(dispute.getReasonCode());
        suggestion.setDamageLevel(damageLevel);
        suggestion.setPartyRole(role);
        suggestion.setRuleCode(rule.getRuleCode());
        suggestion.setRuleVersion(rule.getVersion());
        suggestion.setLiability(rule.getDefaultLiability());
        suggestion.setRatio(rule.getDefaultRatio());
        suggestion.setRefundAmount(refund);
        suggestion.setReleaseAmount(order.getAmount().subtract(refund));
        suggestion.setFactors(rule.getFactors());
        return suggestion;
    }

    private Optional<RuleCatalog> findRule(ReasonCode reason, DamageLevel damage, RuleParty role) {
        Optional<RuleCatalog> rule = lookup(reason, damage, role);
        if (rule.isEmpty() && role != RuleParty.ANY) {
            rule = lookup(reason, damage, RuleParty.ANY);
        }
        if (rule.isEmpty() && damage != DamageLevel.ANY) {
            rule = lookup(reason, DamageLevel.ANY, role);
        }
        if (rule.isEmpty() && damage != DamageLevel.ANY && role != RuleParty.ANY) {
            rule = lookup(reason, DamageLevel.ANY, RuleParty.ANY);
        }
        return rule;
    }

    private Optional<RuleCatalog> lookup(ReasonCode reason, DamageLevel damage, RuleParty role) {
        return ruleRepository.findFirstByReasonCodeAndDamageLevelAndPartyRoleAndEnabledTrueOrderByIdAsc(
                reason, damage, role);
    }
}
