package com.campus.bounty.dispute;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 规则库种子补齐。
 *
 * <p>为什么需要它：迁移脚本只在执行迁移的那个库上写规则。测试库（H2 create-drop）、
 * 只跑过 {@code schema.sql} 的演示库、以及新建的本地库，规则表都是空的——
 * 空表下第一次判责就会报「未找到适用规则」，看起来像代码坏了。
 *
 * <p>只补缺行，不覆盖已有行：管理员上线后把 LATE_MODERATE 从 30% 调成 40%，
 * 重启一次服务就被改回 30%，那这套规则库就没人敢用了。
 *
 * <p>数据与 {@code 2026-11-22-s5-liability.sql} §3 + {@code 2026-12-10-rule-scope-key.sql} §2
 * 完全一致（15 条业务规则 + 2 条兜底），包括子原因与影响范围两列的取值。
 * 三处要一起改：本类、S5 种子脚本、Phase 2 回填脚本；{@code RuleScopeMappingTest} 会逐条比对。
 */
@Slf4j
@Component
// 必须比演示数据、定时任务都早：DemoDataSeeder 一启动就会发起争议，规则表还是空的就会被拒
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class RuleCatalogBootstrap implements ApplicationRunner {
    private final RuleCatalogRepository ruleRepository;

    /**
     * 一条规则的身份：code 唯一，reason × subReason × impact × party 四元组也唯一。
     *
     * <p>{@code damage} 还在，但已经退出唯一键：它只表示平台认定的严重度（信用扣分用）。
     */
    private record Seed(String code, String reason, String subReason, String impact, DamageLevel damage,
                        RuleParty party, Liability liability, String ratio, String factors) {
    }

    private static final List<Seed> SEEDS = List.of(
            // --- 业务规则 15 条 ---
            new Seed("NOT_DELIVERED_TOTAL", "NOT_DELIVERED", "ANY", "ANY", DamageLevel.TOTAL, RuleParty.ANY,
                    Liability.SELLER, "1.00", "有无交付凭证；是否超过约定 deadline；卖家是否失联 >48h"),
            new Seed("LATE_MINOR", "LATE", "LATE_LE_1H", "PARTIAL_TIME", DamageLevel.MINOR, RuleParty.ANY,
                    Liability.SELLER, "0.10", "迟延 1h 内；已交付且质量合格"),
            new Seed("LATE_MODERATE", "LATE", "LATE_1_TO_6H", "PARTIAL_TIME", DamageLevel.MODERATE, RuleParty.ANY,
                    Liability.SELLER, "0.30", "迟延 1-6h；或影响买家后续安排"),
            new Seed("LATE_MAJOR", "LATE", "LATE_GT_6H", "PARTIAL_TIME", DamageLevel.MAJOR, RuleParty.ANY,
                    Liability.SELLER, "0.50", "迟延 >6h；或导致服务目的落空"),
            new Seed("MISMATCH_MINOR", "MISMATCH", "MINOR_DIFF", "PARTIAL_ITEM", DamageLevel.MINOR, RuleParty.ANY,
                    Liability.SELLER, "0.30", "次要项不符（包装、格式、附加要求）"),
            new Seed("MISMATCH_MAJOR", "MISMATCH", "CORE_DIFF", "PARTIAL_ITEM", DamageLevel.MAJOR, RuleParty.ANY,
                    Liability.SELLER, "0.50", "核心项不符但仍有部分价值"),
            new Seed("MISMATCH_SEVERE", "MISMATCH", "NOT_AS_AGREED", "WHOLE_ORDER", DamageLevel.SEVERE, RuleParty.ANY,
                    Liability.SELLER, "1.00", "完全不是约定内容，如代做 A 课交 B 课"),
            new Seed("QUALITY_MINOR", "QUALITY", "MINOR_DEFECT", "PARTIAL_ITEM", DamageLevel.MINOR, RuleParty.ANY,
                    Liability.SELLER, "0.30", "可用但有明显瑕疵"),
            new Seed("QUALITY_MAJOR", "QUALITY", "NEEDS_REWORK", "PARTIAL_ITEM", DamageLevel.MAJOR, RuleParty.ANY,
                    Liability.SELLER, "0.50", "需大量返工"),
            new Seed("QUALITY_TOTAL", "QUALITY", "UNUSABLE", "WHOLE_ORDER", DamageLevel.TOTAL, RuleParty.ANY,
                    Liability.SELLER, "1.00", "完全不可用（抄袭、错误答案）"),
            new Seed("DAMAGE_MAJOR", "DAMAGE", "ANY", "ANY", DamageLevel.MAJOR, RuleParty.ANY,
                    Liability.SELLER, "1.00", "取送件场景；有无交接凭证；退款上限为标的物价值"),
            new Seed("NO_SHOW_SELLER", "NO_SHOW", "SELLER_NO_SHOW", "WHOLE_ORDER", DamageLevel.MODERATE, RuleParty.SELLER,
                    Liability.SELLER, "0.20", "约定时间地点；卖家未到场且未提前告知；买家白等"),
            new Seed("NO_SHOW_BUYER", "NO_SHOW", "BUYER_NO_SHOW", "WHOLE_ORDER", DamageLevel.MODERATE, RuleParty.BUYER,
                    Liability.BUYER, "0.80", "买家未到场且未告知；退 80%，20% 作卖家时间成本补偿"),
            new Seed("OFF_PLATFORM", "OFF_PLATFORM", "ANY", "ANY", DamageLevel.ANY, RuleParty.ANY,
                    Liability.UNDETERMINED, "0.00", "平台不担保；仅记录信用事件，不动用托管资金"),
            new Seed("ABUSE_APPEAL", "ABUSE", "ANY", "ANY", DamageLevel.ANY, RuleParty.ANY,
                    Liability.BUYER, "0.00", "一学期申诉 >=3 次且全部驳回；驳回并计罚"),
            // --- 系统兜底 2 条（reason_code 是保留伪值，不对应账单争议类型）---
            new Seed("FORCE_MAJEURE", "FORCE_MAJEURE", "ANY", "ANY", DamageLevel.ANY, RuleParty.ANY,
                    Liability.FORCE_MAJEURE, "1.00", "极端天气/突发疾病/校园封控；全额退但不记责任、不扣信用分"),
            new Seed("NO_EVIDENCE_BOTH", "NO_EVIDENCE", "ANY", "ANY", DamageLevel.ANY, RuleParty.ANY,
                    Liability.BOTH, "0.50", "双方均逾期未举证；各承担一半，案件不得挂起")
    );

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int inserted = 0;
        for (Seed seed : SEEDS) {
            if (ruleRepository.findByRuleCode(seed.code()).isPresent()) {
                continue;
            }
            // 管理员可能已经为同一四元组建了自定义规则，撞 uk_rule_scope_key 会直接启动失败
            if (ruleRepository.existsByReasonCodeAndSubReasonCodeAndImpactScopeAndPartyRole(
                    seed.reason(), seed.subReason(), seed.impact(), seed.party())) {
                log.warn("规则库已存在 {} / {} / {} / {} 的口径，跳过种子 {}",
                        seed.reason(), seed.subReason(), seed.impact(), seed.party(), seed.code());
                continue;
            }
            RuleCatalog rule = new RuleCatalog();
            rule.setRuleCode(seed.code());
            rule.setReasonCode(seed.reason());
            rule.setSubReasonCode(seed.subReason());
            rule.setImpactScope(seed.impact());
            rule.setDamageLevel(seed.damage());
            rule.setPartyRole(seed.party());
            rule.setDefaultLiability(seed.liability());
            rule.setDefaultRatio(new BigDecimal(seed.ratio()));
            rule.setFactors(seed.factors());
            rule.setEnabled(true);
            ruleRepository.save(rule);
            inserted++;
        }
        if (inserted > 0) {
            log.info("判责规则库补齐 {} 条种子（共 {} 条）", inserted, SEEDS.size());
        }
    }
}
