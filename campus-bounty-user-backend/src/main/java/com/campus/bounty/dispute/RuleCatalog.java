package com.campus.bounty.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 判责规则。判责不靠拍脑袋，靠 reason_code × sub_reason_code × impact_scope × party_role 查这张表。
 * 修改必须写版本快照（见 t_rule_catalog_history）。
 *
 * <p>{@code damage_level} 仍然保留、仍然非空，但<b>不再参与唯一键</b>：
 * Phase 2 起它只表示「平台认定的严重度」，用于信用扣分档位与旧口径的兼容回退，
 * 不再决定退款比例。同一子原因的不同严重度可以各有一条规则，旧三元组唯一键
 * 会把这误判成冲突，所以键换成了四元组（见 2026-12-10-rule-scope-key.sql）。
 */
@Entity
@Table(name = "t_rule_catalog", uniqueConstraints = {
        @UniqueConstraint(name = "uk_rule_code", columnNames = "rule_code"),
        @UniqueConstraint(name = "uk_rule_scope_key",
                columnNames = {"reason_code", "sub_reason_code", "impact_scope", "party_role"})})
@Getter
@Setter
public class RuleCatalog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_code", nullable = false, length = 32)
    private String ruleCode;

    /**
     * 争议类型。刻意用 String 而不是 {@link ReasonCode} 枚举：
     * 规则库里还有 FORCE_MAJEURE / NO_EVIDENCE 这类保留伪值，它们不是账单争议类型，
     * 一旦映射成枚举，读到这两行就会抛枚举转换异常，整个规则库加载失败。
     */
    @Column(name = "reason_code", nullable = false, length = 24)
    private String reasonCode;

    /**
     * 场景化二级原因。刻意用 {@link String} 而不是 {@link SubReasonCode} 枚举：
     * 规则行里有 {@code ANY} 通配值和 FORCE_MAJEURE / NO_EVIDENCE 这类保留伪 reason，
     * 一旦映射成枚举，读到这些行就会抛转换异常，整个规则库加载失败。
     * 用户侧的 RefundClaim / DisputeCase 才用枚举。
     */
    @Column(name = "sub_reason_code", nullable = false, length = 32)
    private String subReasonCode = "ANY";

    /**
     * 客观影响范围。同样用 String：规则里的 ANY 不是 {@link ImpactScope#ANY} 的用户可选项，
     * 而是一个「该维度不设限」的声明。
     */
    @Column(name = "impact_scope", nullable = false, length = 24)
    private String impactScope = "ANY";

    /** 平台认定的严重度：不再决定退款比例，只服务信用扣分与旧口径回退 */
    @Enumerated(EnumType.STRING)
    @Column(name = "damage_level", nullable = false, length = 16)
    private DamageLevel damageLevel = DamageLevel.ANY;

    @Enumerated(EnumType.STRING)
    @Column(name = "party_role", nullable = false, length = 8)
    private RuleParty partyRole = RuleParty.ANY;

    @Enumerated(EnumType.STRING)
    @Column(name = "default_liability", nullable = false, length = 16)
    private Liability defaultLiability;

    /** 退给买家的比例，release = amount - refund */
    @Column(name = "default_ratio", nullable = false, precision = 5, scale = 2)
    private BigDecimal defaultRatio;

    @Column(nullable = false, length = 300)
    private String factors;

    @Column(nullable = false)
    private int version = 1;

    /** 表里是 TINYINT；不写 columnDefinition 时 Hibernate 按 bit(1) 校验，MySQL validate 会判类型不符 */
    @Column(nullable = false, columnDefinition = "tinyint")
    private boolean enabled = true;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    /**
     * MySQL 侧靠 {@code ON UPDATE CURRENT_TIMESTAMP} 自动刷新，H2 不执行这个子句——
     * 测试里改完比例 updatedAt 还是旧值，会让人误判「没写进去」。这里手动兜住。
     */
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }
}
