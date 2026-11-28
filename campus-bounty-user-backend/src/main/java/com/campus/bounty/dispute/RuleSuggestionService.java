package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.RuleMatch;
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
        RuleMatch match = matchFor(dispute.getReasonCode(), damageLevel, role);

        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        BigDecimal refund = order.getAmount().multiply(match.ratio())
                .setScale(2, RoundingMode.HALF_UP);

        RuleSuggestion suggestion = new RuleSuggestion();
        suggestion.setCaseId(dispute.getId());
        suggestion.setReasonCode(dispute.getReasonCode());
        suggestion.setDamageLevel(damageLevel);
        suggestion.setPartyRole(role);
        suggestion.setRuleCode(match.ruleCode());
        suggestion.setRuleVersion(match.ruleVersion());
        suggestion.setLiability(match.liability());
        suggestion.setRatio(match.ratio());
        suggestion.setRefundAmount(refund);
        suggestion.setReleaseAmount(order.getAmount().subtract(refund));
        suggestion.setFactors(match.factors());
        return suggestion;
    }

    /**
     * 按「争议类型 × 损害程度 × 违约方」查一次规则，四级回退后仍查不到就报错。
     *
     * <p>裁决、举证、小法庭三条路径都从这里取口径，不再各自实现一套回退逻辑——
     * 三处各写一遍，迟早有一处漏掉通配回退，同一个案子就会给出两个比例。
     */
    public RuleMatch matchFor(ReasonCode reason, DamageLevel damage, RuleParty party) {
        if (reason == null) {
            throw new BizException("请选择争议事由");
        }
        DamageLevel level = damage == null ? DamageLevel.ANY : damage;
        RuleParty role = party == null ? RuleParty.ANY : party;
        RuleCatalog rule = findRule(reason, level, role)
                .orElseThrow(() -> new BizException(
                        "未找到适用于 " + reason + " / " + level + " 的判责规则，请调整损害程度或先维护规则库"));
        return new RuleMatch(rule.getRuleCode(), rule.getVersion(),
                rule.getDefaultLiability(), rule.getDefaultRatio(), rule.getFactors());
    }

    /**
     * 该争议类型在这个损害程度上到底有没有可用的判责口径。
     *
     * <p>只要任一 party_role 有启用规则即算有；精确损害程度查不到时，还要看一眼
     * 通配（damage_level = ANY）的规则——否则会出现「matchFor 能查到、hasRule 说没有」
     * 的自相矛盾，调用方会拿这个 false 去拒绝一个本可受理的案件。
     */
    public boolean hasRule(ReasonCode reason, DamageLevel damage) {
        if (reason == null) {
            return false;
        }
        DamageLevel level = damage == null ? DamageLevel.ANY : damage;
        if (ruleRepository.existsByReasonCodeAndDamageLevelAndEnabledTrue(reason.name(), level)) {
            return true;
        }
        return level != DamageLevel.ANY
                && ruleRepository.existsByReasonCodeAndDamageLevelAndEnabledTrue(reason.name(), DamageLevel.ANY);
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
                reason.name(), damage, role);
    }
}
