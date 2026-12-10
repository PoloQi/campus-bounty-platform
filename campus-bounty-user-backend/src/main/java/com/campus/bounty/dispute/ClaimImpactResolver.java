package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 事实 → 旧判责档位的兼容派生器，也是新原因树的唯一校验入口。
 *
 * <p>为什么要有它：Phase 1 不动那 17 条规则表，规则表的 key 仍是
 * {@code reason_code × damage_level × party_role}。用户改答「发生了什么 + 影响到什么」
 * 之后，必须有人把这两个客观事实折算回旧五档，才能继续走原有的判责与扣分链路。
 * 折算只放在这里一处，{@code trade} 侧只调用、不复制映射表——两张表迟早会漂移，
 * 而漂移的后果是「能申请退款、不能升级争议」。
 *
 * <p><b>damageLevel 不是让用户自选的严重度。</b>它是「事实 → 旧档位」的映射结果；
 * 事实本身有争议时，裁决人仍可在裁决单上覆盖 {@code damageLevel}。
 * Phase 2 会把规则 key 换成 {@code reason × subReason × impactScope × party}，
 * 那时这里的派生只保留给信用扣分档位使用。
 *
 * <p>无状态、纯函数。写库、改状态一律不在这里做。
 */
@Component
public class ClaimImpactResolver {

    /**
     * 派生旧判责档位。永不返回 {@link DamageLevel#ANY}：
     * {@code t_refund_claim.damage_level} 是 NOT NULL，写进通配值就等于把「未定」当成了事实。
     *
     * <p>除 {@link SubReasonCode#OTHER}（以及旧数据的 {@link SubReasonCode#UNSPECIFIED}）外，
     * 影响范围不改变档位——档位由子原因自己决定，影响范围只用于展示与 Phase 2 查表。
     */
    public DamageLevel deriveDamage(ReasonCode reason, SubReasonCode subReason, ImpactScope impact) {
        SubReasonCode leaf = subReason == null ? SubReasonCode.UNSPECIFIED : subReason;
        if (leaf == SubReasonCode.OTHER || leaf == SubReasonCode.UNSPECIFIED) {
            return damageForImpact(impact);
        }
        if (reason != null && leaf.parent() != reason) {
            // 调用方还没校验过 parent：这里直接拒，避免「质量问题 + 迟到叶子」这种组合被折算成 MINOR
            throw new BizException("问题类型与所选事由不一致，请重新选择");
        }
        return leaf.legacyDamage();
    }

    /** 「其他」与旧数据没有天然档位，只能按影响范围粗分；实在没有信息时按中等 */
    private DamageLevel damageForImpact(ImpactScope impact) {
        if (impact == null || impact == ImpactScope.ANY) {
            return DamageLevel.MODERATE;
        }
        return switch (impact) {
            case WHOLE_ORDER, UNUSABLE -> DamageLevel.TOTAL;
            case PARTIAL_TIME -> DamageLevel.MINOR;
            case PARTIAL_ITEM, EXTRA_LOSS -> DamageLevel.MODERATE;
            case ANY -> DamageLevel.MODERATE;
        };
    }

    /** 该一级原因下的默认叶子：旧客户端没给子原因、或升级时换了主因但没重选时用 */
    public SubReasonCode defaultSubReason(ReasonCode reason) {
        if (reason == null) {
            return SubReasonCode.UNSPECIFIED;
        }
        var leaves = SubReasonCode.selectableFor(reason);
        return leaves.isEmpty() ? SubReasonCode.UNSPECIFIED : leaves.get(0);
    }

    /**
     * 只给了事由、没给具体情形时，这个事由默认按哪一档算。
     *
     * <p>用途：退款单里的「具体情形」「影响范围」是可选的（见 {@code RefundClaimService#create}），
     * 但 {@code t_refund_claim.damage_level} 是 NOT NULL，且信用扣分要读它，所以必须落一个值。
     * 取值规则 = 该事由第一个用户可选叶子的兼容档位，例如质量类默认「可用但有明显瑕疵」= MINOR。
     *
     * <p>这是「留白的代价」：买家不细说，就只能按该事由最轻的口径起算退款比例。
     * 觉得判轻了的买家可以申请平台介入，管理员在裁决时按证据改档；不替代任何人的判断。
     */
    public DamageLevel defaultDamage(ReasonCode reason) {
        SubReasonCode leaf = defaultSubReason(reason);
        return leaf == SubReasonCode.UNSPECIFIED ? DamageLevel.MODERATE : leaf.legacyDamage();
    }

    /**
     * 解析子原因。空值退回该主因的默认叶子（旧客户端兼容）；
     * 给了值就必须是已知枚举，且必须属于这个主因。
     */
    public SubReasonCode resolveSubReason(ReasonCode reason, String raw) {
        if (raw == null || raw.isBlank()) {
            return defaultSubReason(reason);
        }
        SubReasonCode parsed;
        try {
            parsed = SubReasonCode.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new BizException("未知的问题类型：" + raw);
        }
        if (parsed == SubReasonCode.UNSPECIFIED) {
            return defaultSubReason(reason);
        }
        if (reason != null && parsed.parent() != reason) {
            throw new BizException("所选问题类型不属于「" + reason + "」，请重新选择");
        }
        return parsed;
    }

    /**
     * 解析影响范围。空值取子原因的默认值；给了值就必须在该子原因允许的集合里。
     * {@link ImpactScope#ANY} 是规则通配值，不接受用户提交。
     */
    public ImpactScope resolveImpact(String raw, SubReasonCode subReason) {
        SubReasonCode leaf = subReason == null ? SubReasonCode.UNSPECIFIED : subReason;
        if (raw == null || raw.isBlank()) {
            return leaf.defaultImpact() == ImpactScope.ANY ? ImpactScope.WHOLE_ORDER : leaf.defaultImpact();
        }
        ImpactScope parsed;
        try {
            parsed = ImpactScope.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new BizException("未知的影响范围：" + raw);
        }
        if (parsed == ImpactScope.ANY) {
            throw new BizException("请选择影响范围");
        }
        if (leaf != SubReasonCode.UNSPECIFIED && !leaf.allowedImpacts().contains(parsed)) {
            throw new BizException("该问题类型下不能选择这个影响范围，请重新选择");
        }
        return parsed;
    }

    /** 解析 Phase 1 开放的诉求；补做/补偿明确拒绝，而不是静默降级成退款 */
    public RemedyType resolveRemedy(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        RemedyType parsed;
        try {
            parsed = RemedyType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new BizException("未知的处理方式：" + raw);
        }
        if (!RemedyType.phaseOneSelectable().contains(parsed)) {
            throw new BizException("补做 / 补偿暂未开放，请先选择退款方式");
        }
        return parsed;
    }

    /**
     * 角色与场景校验。
     *
     * <p>三条硬约束：
     * <ul>
     *   <li>「接单者未到场」只能买家提；「买家未到场」「恶意申诉」只能接单者提——</li>
     *       让申请人自选「我没到场」会导致他主动认责，这不是表单该给人的选项；
     *   <li>未交付 / 迟到 / 爽约只在服务进行中成立，售后只能谈内容、质量、损坏、私下交易；</li>
     *   <li>影响范围必须在该子原因允许的集合内。</li>
     * </ul>
     *
     * @param afterSale     是否售后（已完成订单）。卖家申诉（RECLAIM）不是售后，传 false
     * @param actorRole     发起人是谁的一方
     */
    public void validateSelection(ReasonCode reason, SubReasonCode subReason, ImpactScope impact,
                                  PartyRole actorRole, boolean afterSale) {
        if (subReason == null || subReason == SubReasonCode.UNSPECIFIED) {
            return;
        }
        if (reason != null && subReason.parent() != reason) {
            throw new BizException("问题类型与所选事由不一致，请重新选择");
        }
        if (subReason.buyerOnly() && actorRole != PartyRole.BUYER) {
            throw new BizException("「接单者未按约到场」只能由买家提出");
        }
        if (subReason.sellerOnly() && actorRole != PartyRole.SELLER) {
            throw new BizException("「" + subReason + "」只能由接单者提出");
        }
        if (afterSale && subReason.ongoingOnly()) {
            throw new BizException("订单已完成，未交付 / 迟到 / 爽约只能在服务进行中提出；售后请选择内容、质量或损坏问题");
        }
        if (impact != null && impact != ImpactScope.ANY && !subReason.allowedImpacts().contains(impact)) {
            throw new BizException("该问题类型下不能选择这个影响范围，请重新选择");
        }
    }
}
