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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 判责建议。同一组事实换谁来判，都应得到同一个默认值。
 *
 * <p>Phase 2 起有两套查表口径并存，用途不同、不能互相替代：
 * <ul>
 *   <li><b>新维度</b> {@code reason × subReason × impact × party}：决定退款比例。
 *       用户回答的是「发生了什么 / 影响到什么」，这两件事才是可观察的事实；</li>
 *   <li><b>旧维度</b> {@code reason × damage × party}：只作兼容回退。
 *       案件没有子原因（Phase 1 之前的旧案件、旧客户端、卖家直接立案）时走这条。</li>
 * </ul>
 *
 * <p>新维度查不到时依次降级：先在该事由的规则里按 8 级回退找，仍找不到再走旧维度四级回退，
 * 最后才报错。<b>绝不替管理员编一个比例</b>——编出来的刻度等于又回到了拍脑袋。
 */
@Service
@RequiredArgsConstructor
public class RuleSuggestionService {
    /** 新维度回退阶梯的通配符字面量，与数据库列里的存储值一致 */
    private static final String ANY = "ANY";

    private final RuleCatalogRepository ruleRepository;
    private final DisputeCaseRepository caseRepository;
    private final TradeOrderRepository orderRepository;

    public RuleSuggestion suggest(Long caseId, DamageLevel damageLevel, RuleParty partyRole) {
        return suggest(caseId, damageLevel, partyRole, null, null);
    }

    /**
     * 判责建议。案件已有的子原因/影响范围优先，请求显式给了就以请求为准
     * （管理员在裁决表单里改事实时用得上）；两者都没有时退回旧维度。
     *
     * <p>{@code damageLevel} 仍然必填：它没退出舞台，只是从「决定比例」变成
     * 「平台认定的严重度」，继续供信用扣分使用。
     */
    public RuleSuggestion suggest(Long caseId, DamageLevel damageLevel, RuleParty partyRole,
                                  SubReasonCode subReason, ImpactScope impactScope) {
        if (damageLevel == null || damageLevel == DamageLevel.ANY) {
            throw new BizException("请选择损害程度");
        }
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isActive()) {
            throw new BizException("案件已结束，不能再给出判责建议");
        }
        RuleParty role = partyRole == null ? RuleParty.ANY : partyRole;
        SubReasonCode sub = subReason != null ? subReason : dispute.getSubReasonCode();
        ImpactScope impact = impactScope != null ? impactScope : dispute.getImpactScope();

        RuleMatch match = matchFor(dispute.getReasonCode(), sub, impact, damageLevel, role);

        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        BigDecimal refund = order.getAmount().multiply(match.ratio())
                .setScale(2, RoundingMode.HALF_UP);

        RuleSuggestion suggestion = new RuleSuggestion();
        suggestion.setCaseId(dispute.getId());
        suggestion.setReasonCode(dispute.getReasonCode());
        suggestion.setDamageLevel(damageLevel);
        suggestion.setPartyRole(role);
        suggestion.setSubReasonCode(match.subReasonCode());
        suggestion.setImpactScope(match.impactScope());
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
     * 旧口径：按「争议类型 × 损害程度 × 违约方」四级回退查一次规则。
     *
     * <p><b>这个方法必须保持纯旧逻辑</b>，不要顺手改成新维度查找：
     * {@code QUALITY_MAJOR} 与 {@code QUALITY_ANY} 在新维度下都是 {@code ANY/ANY}，
     * 混进来就会选错行，{@code RuleSuggestionTest.falls_back_to_the_any_damage_rule} 会当场回归。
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
        return toMatch(rule);
    }

    /**
     * 新口径：{@code reason × subReason × impact × party}，带 8 级回退。
     *
     * <p>子原因或影响范围为「未指定 / ANY」时等价于旧口径（直接委托旧重载），
     * 这样旧案件、旧客户端、卖家直接立案都不需要额外分支。
     */
    public RuleMatch matchFor(ReasonCode reason, SubReasonCode subReason, ImpactScope impact,
                              DamageLevel damage, RuleParty party) {
        if (reason == null) {
            throw new BizException("请选择争议事由");
        }
        String sub = scopeCode(subReason);
        String scope = scopeCode(impact);
        if (ANY.equals(sub) && ANY.equals(scope)) {
            return matchFor(reason, damage, party);
        }
        RuleParty role = party == null ? RuleParty.ANY : party;
        RuleCatalog rule = findBest(reason, sub, scope, damage, role)
                .orElseThrow(() -> new BizException(
                        "未找到适用于 " + reason + " / " + sub + " / " + scope
                                + " 的判责规则，请调整事实描述或先维护规则库"));
        return toMatch(rule);
    }

    /**
     * 该争议类型在这个损害程度上到底有没有可用的判责口径（旧口径）。
     *
     * <p>语义是「任一 party_role 有启用规则即算有」：{@code NO_SHOW} 只有卖家版和买家版，
     * 若按某一方去查会得到 false，用户就会被挡在一个本可受理的案子外。
     * 因此这里对全部启用行做扫描，不按 party 过滤。
     */
    public boolean hasRule(ReasonCode reason, DamageLevel damage) {
        if (reason == null) {
            return false;
        }
        DamageLevel level = damage == null ? DamageLevel.ANY : damage;
        return rows(reason).stream().anyMatch(rule -> damageMatches(rule, level));
    }

    /**
     * 新口径的可受理判断：只要有一条启用规则能命中「新维度或旧维度」，就算有。
     *
     * <p>与 {@link #matchFor(ReasonCode, SubReasonCode, ImpactScope, DamageLevel, RuleParty)}
     * 共用同一批行与同一组匹配谓词，不会出现「hasRule 说有、matchFor 说没有」的自相矛盾。
     * 子原因与影响范围都为空时直接委托旧重载。
     */
    public boolean hasRule(ReasonCode reason, SubReasonCode subReason, ImpactScope impact, DamageLevel damage) {
        if (reason == null) {
            return false;
        }
        String sub = scopeCode(subReason);
        String scope = scopeCode(impact);
        if (ANY.equals(sub) && ANY.equals(scope)) {
            return hasRule(reason, damage);
        }
        DamageLevel level = damage == null ? DamageLevel.ANY : damage;
        // 事实侧未指定的一维不设限（null）；指定了就要求规则列相等或是 ANY
        String subNeed = ANY.equals(sub) ? null : sub;
        String scopeNeed = ANY.equals(scope) ? null : scope;
        return rows(reason).stream()
                .anyMatch(rule -> (matchDim(subNeed, rule.getSubReasonCode())
                        && matchDim(scopeNeed, rule.getImpactScope()))
                        || damageMatches(rule, level));
    }

    private List<RuleCatalog> rows(ReasonCode reason) {
        return ruleRepository.findAllByReasonCodeAndEnabledTrueOrderByIdAsc(reason.name());
    }

    /**
     * 新维度内部按 6 级回退，仍未命中再交给旧口径。
     *
     * <pre>
     *   精确 sub + 精确 impact + 精确 party → … + 忽略 party
     *   → 精确 sub + 忽略 impact + 精确 party → … + 忽略 party
     *   → 忽略 sub + 精确 impact + 精确 party → … + 忽略 party
     * </pre>
     *
     * <p>阶梯里的 {@code null} 表示「这一维不设限」，与规则列里的 {@code ANY} 是两件事：
     * 前者是「事实没给」，后者是「规则声明不区分」。
     *
     * <p>为什么不是计划里写的八级：第 7、8 级是「连 sub 与 impact 都不设限」，
     * 那正好等于旧口径能查到的 {@code ANY/ANY} 行；但一个事由下可能有<b>多条</b>
     * {@code ANY/ANY} 行（如 QUALITY_MAJOR 与 QUALITY_ANY），按插入顺序取第一条
     * 会绕过 damage 直接选中 50%，把「小瑕疵」判成「需大量返工」的比例。
     * 交给旧口径四级回退，同一批行会按 damage 精确命中，既保持了事由级兜底，
     * 又不会用错严重度对应的规则。
     */
    private Optional<RuleCatalog> findBest(ReasonCode reason, String sub, String scope,
                                           DamageLevel damage, RuleParty role) {
        List<RuleCatalog> rows = rows(reason);
        String subNeed = ANY.equals(sub) ? null : sub;
        String scopeNeed = ANY.equals(scope) ? null : scope;
        String partyNeed = role == null || role == RuleParty.ANY ? null : role.name();
        for (String[] step : ladder(subNeed, scopeNeed, partyNeed)) {
            Optional<RuleCatalog> hit = rows.stream()
                    .filter(rule -> matchDim(step[0], rule.getSubReasonCode())
                            && matchDim(step[1], rule.getImpactScope())
                            && matchDim(step[2], rule.getPartyRole().name()))
                    .findFirst();
            if (hit.isPresent()) {
                return hit;
            }
        }
        // 新维度确实没有：退回旧口径，让 Phase 1 之前立下的案子照常出结论
        return findRule(reason, damage, role == null ? RuleParty.ANY : role);
    }

    private List<String[]> ladder(String sub, String scope, String party) {
        List<String[]> steps = new ArrayList<>(6);
        steps.add(new String[]{sub, scope, party});
        steps.add(new String[]{sub, scope, null});
        steps.add(new String[]{sub, null, party});
        steps.add(new String[]{sub, null, null});
        steps.add(new String[]{null, scope, party});
        steps.add(new String[]{null, scope, null});
        return steps;
    }

    /**
     * 单维度匹配：事实侧没给（null）即视为不设限；给了则要求规则列相等，
     * 或者规则自己声明不区分（{@code ANY}）。
     */
    private boolean matchDim(String need, String ruleValue) {
        return need == null || need.equals(nvl(ruleValue)) || ANY.equals(nvl(ruleValue));
    }

    /** 旧口径匹配：损害程度相等或规则不区分 */
    private boolean damageMatches(RuleCatalog rule, DamageLevel damage) {
        return rule.getDamageLevel() == damage || rule.getDamageLevel() == DamageLevel.ANY;
    }

    private RuleMatch toMatch(RuleCatalog rule) {
        return new RuleMatch(rule.getRuleCode(), rule.getVersion(),
                rule.getDefaultLiability(), rule.getDefaultRatio(), rule.getFactors(),
                nvl(rule.getSubReasonCode()), nvl(rule.getImpactScope()));
    }

    /** 用户侧枚举 → 规则列里的字符串；未指定一律归一到 ANY */
    private String scopeCode(SubReasonCode sub) {
        return sub == null || sub == SubReasonCode.UNSPECIFIED ? ANY : sub.name();
    }

    private String scopeCode(ImpactScope impact) {
        return impact == null || impact == ImpactScope.ANY ? ANY : impact.name();
    }

    private String nvl(String value) {
        return value == null || value.isBlank() ? ANY : value;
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
