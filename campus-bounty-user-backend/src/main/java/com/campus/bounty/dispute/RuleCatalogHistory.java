package com.campus.bounty.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 规则变更快照。改一条比例不是改个数字，而是改了一个判罚口径——
 * 留了快照才能回答「上个月那批案子当时是按什么比例判的」。
 *
 * <p>只记旧值和新值，不试图重建整行：历史裁决靠 (rule_code, rule_version) 回查，
 * 这里的职责是解释版本是怎么走到今天的。
 */
@Entity
@Table(name = "t_rule_catalog_history", uniqueConstraints =
        @UniqueConstraint(name = "uk_rule_history", columnNames = {"rule_code", "version"}))
@Getter
@Setter
public class RuleCatalogHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_code", nullable = false, length = 32)
    private String ruleCode;

    /** 变更后的版本号，与 uk_rule_history 一起保证一个版本只有一条快照 */
    @Column(nullable = false)
    private int version;

    @Column(name = "old_ratio", precision = 5, scale = 2)
    private BigDecimal oldRatio;

    @Column(name = "new_ratio", precision = 5, scale = 2)
    private BigDecimal newRatio;

    @Enumerated(EnumType.STRING)
    @Column(name = "old_liability", length = 16)
    private Liability oldLiability;

    @Enumerated(EnumType.STRING)
    @Column(name = "new_liability", length = 16)
    private Liability newLiability;

    @Column(name = "old_enabled", columnDefinition = "tinyint")
    private Boolean oldEnabled;

    @Column(name = "new_enabled", columnDefinition = "tinyint")
    private Boolean newEnabled;

    @Column(name = "changed_by")
    private Long changedBy;

    /** 调整理由。没有理由的调比例等于没有留痕，服务层强制必填 */
    @Column(length = 300)
    private String note;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
