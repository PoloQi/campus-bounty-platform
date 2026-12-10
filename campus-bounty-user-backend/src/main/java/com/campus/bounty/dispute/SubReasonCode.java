package com.campus.bounty.dispute;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 场景化二级原因：原因树的叶子，用户真正在选的东西。
 *
 * <p>为什么要有它：原来的「损害程度」是跨场景的抽象刻度（轻微/中等/严重/重大/全部损失），
 * 用户没有稳定参照系，前端文案本身互相重叠；而这个自选档位又会原样进入判责表，
 * 等于申请人自己决定能退多少钱、对方扣多少分。这里改成「发生了什么」——
 * 迟到 6 小时、交的东西不对、物品损坏本来就是三件不同的事，各自有自己的叶子。
 *
 * <p>每个叶子带三件东西：
 * <ul>
 *   <li>{@code parent}：属于哪个一级原因（沿用 {@link ReasonCode}）；</li>
 *   <li>{@code legacyDamage}：Phase 1 兼容映射到旧五档，让现有 17 条规则表继续可用；</li>
 *   <li>{@code allowedImpacts}：该场景下用户能选的影响范围。</li>
 * </ul>
 *
 * <p>{@link #UNSPECIFIED} 只服务旧数据与旧客户端，不出现在任何用户界面上。
 *
 * <p><b>不要把它做成自由文本</b>：规则表要按它查比例，自由文本没法查表。
 * 也不要复用 {@code TradeCategories}——那表达的是服务分类，不是事故原因。
 */
public enum SubReasonCode {
    /** 旧数据 / 旧客户端占位，不属于任何一级原因，不对用户展示 */
    UNSPECIFIED(null, DamageLevel.MODERATE, ImpactScope.ANY),

    // ---- 未交付（只有一条 reason 级规则，两个叶子派生同一档 TOTAL）----
    NEVER_STARTED(ReasonCode.NOT_DELIVERED, DamageLevel.TOTAL, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),
    REFUSED(ReasonCode.NOT_DELIVERED, DamageLevel.TOTAL, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),

    // ---- 迟到：按客观时长拆成三个叶子，正好对上 LATE_MINOR / MODERATE / MAJOR ----
    LATE_LE_1H(ReasonCode.LATE, DamageLevel.MINOR, ImpactScope.PARTIAL_TIME),
    LATE_1_TO_6H(ReasonCode.LATE, DamageLevel.MODERATE, ImpactScope.PARTIAL_TIME),
    LATE_GT_6H(ReasonCode.LATE, DamageLevel.MAJOR, ImpactScope.PARTIAL_TIME),

    // ---- 内容不符 ----
    MINOR_DIFF(ReasonCode.MISMATCH, DamageLevel.MINOR, ImpactScope.PARTIAL_ITEM),
    CORE_DIFF(ReasonCode.MISMATCH, DamageLevel.MAJOR, ImpactScope.PARTIAL_ITEM),
    NOT_AS_AGREED(ReasonCode.MISMATCH, DamageLevel.SEVERE, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),

    // ---- 质量问题 ----
    MINOR_DEFECT(ReasonCode.QUALITY, DamageLevel.MINOR, ImpactScope.PARTIAL_ITEM),
    NEEDS_REWORK(ReasonCode.QUALITY, DamageLevel.MAJOR, ImpactScope.PARTIAL_ITEM),
    UNUSABLE(ReasonCode.QUALITY, DamageLevel.TOTAL, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),

    /**
     * 物品损坏 / 丢失。现有规则只有 DAMAGE_MAJOR（比例 100%），所以必须映射到 MAJOR，
     * 不能映射到 SEVERE——否则 {@code hasRule} 会失败，用户能申请退款却升不了级。
     */
    ITEM_DAMAGED(ReasonCode.DAMAGE, DamageLevel.MAJOR, ImpactScope.EXTRA_LOSS,
            ImpactScope.EXTRA_LOSS, ImpactScope.WHOLE_ORDER),

    /**
     * 安全问题 / 人身风险。Phase 1 同样只能映射到 MAJOR（DAMAGE 现在只有一条 MAJOR 规则）。
     * 业务上要单独区分时，作为独立变更新增 DAMAGE_SAFETY 规则，不要偷偷改这里。
     */
    SAFETY_ISSUE(ReasonCode.DAMAGE, DamageLevel.MAJOR, ImpactScope.EXTRA_LOSS,
            ImpactScope.EXTRA_LOSS, ImpactScope.WHOLE_ORDER),

    // ---- 爽约：两个叶子按发起方区分，规则行也按 party_role 分开 ----
    SELLER_NO_SHOW(ReasonCode.NO_SHOW, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),
    BUYER_NO_SHOW(ReasonCode.NO_SHOW, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),

    // ---- 私下交易 ----
    PRIVATE_TRADE(ReasonCode.OFF_PLATFORM, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),
    EXTRA_CHARGE(ReasonCode.OFF_PLATFORM, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER,
            ImpactScope.WHOLE_ORDER, ImpactScope.EXTRA_LOSS),

    // ---- 恶意申诉（仅接单者侧）----
    ABUSE(ReasonCode.ABUSE, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER, ImpactScope.WHOLE_ORDER),

    /**
     * 其他。唯一没有对应规则行的叶子：可以协商，不能升级小法庭。
     * 明确成「可协商、不可升级」，比凭空补一条 0% 或 50% 的规则更诚实。
     */
    OTHER(ReasonCode.OTHER, DamageLevel.MODERATE, ImpactScope.WHOLE_ORDER,
            ImpactScope.WHOLE_ORDER, ImpactScope.PARTIAL_TIME, ImpactScope.PARTIAL_ITEM,
            ImpactScope.UNUSABLE, ImpactScope.EXTRA_LOSS);

    private final ReasonCode parent;
    private final DamageLevel legacyDamage;
    private final ImpactScope defaultImpact;
    private final Set<ImpactScope> allowedImpacts;

    SubReasonCode(ReasonCode parent, DamageLevel legacyDamage, ImpactScope defaultImpact,
                  ImpactScope... impacts) {
        this.parent = parent;
        this.legacyDamage = legacyDamage;
        this.defaultImpact = defaultImpact;
        this.allowedImpacts = impacts.length == 0
                ? Collections.unmodifiableSet(EnumSet.of(defaultImpact))
                : Collections.unmodifiableSet(EnumSet.of(impacts[0], impacts));
    }

    public ReasonCode parent() {
        return parent;
    }

    /** Phase 1 兼容映射：这个事实在旧五档里对应哪一档；永不返回 ANY */
    public DamageLevel legacyDamage() {
        return legacyDamage;
    }

    public ImpactScope defaultImpact() {
        return defaultImpact;
    }

    public Set<ImpactScope> allowedImpacts() {
        return allowedImpacts;
    }

    /** 未交付 / 迟到 / 爽约只在服务进行中有意义：已完成的订单谈不上「没来」 */
    public boolean ongoingOnly() {
        return parent == ReasonCode.NOT_DELIVERED || parent == ReasonCode.LATE || parent == ReasonCode.NO_SHOW;
    }

    /** 「接单者未到场」只有买家能提 */
    public boolean buyerOnly() {
        return this == SELLER_NO_SHOW;
    }

    /** 「买家未到场」「恶意申诉」只有接单者能提 */
    public boolean sellerOnly() {
        return this == BUYER_NO_SHOW || this == ABUSE;
    }

    /** 用户可选项：不含旧数据占位 */
    public static List<SubReasonCode> userSelectable() {
        return List.of(NEVER_STARTED, REFUSED,
                LATE_LE_1H, LATE_1_TO_6H, LATE_GT_6H,
                MINOR_DIFF, CORE_DIFF, NOT_AS_AGREED,
                MINOR_DEFECT, NEEDS_REWORK, UNUSABLE,
                ITEM_DAMAGED, SAFETY_ISSUE,
                SELLER_NO_SHOW, BUYER_NO_SHOW,
                PRIVATE_TRADE, EXTRA_CHARGE,
                ABUSE, OTHER);
    }

    /** 某个一级原因下的全部叶子（按声明顺序，前端下拉即按此顺序） */
    public static List<SubReasonCode> selectableFor(ReasonCode reason) {
        return userSelectable().stream().filter(code -> code.parent == reason).toList();
    }

    /**
     * 宽松解析：接受枚举名（忽略大小写与空白），解析不到返回 {@link #UNSPECIFIED}。
     * 严格校验（不认识就报错）放在 {@code ClaimImpactResolver#resolveSubReason}。
     */
    public static SubReasonCode of(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNSPECIFIED;
        }
        try {
            return valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return UNSPECIFIED;
        }
    }
}
