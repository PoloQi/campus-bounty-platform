package com.campus.bounty.dispute;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RuleCatalogRepository extends JpaRepository<RuleCatalog, Long> {
    Optional<RuleCatalog> findFirstByReasonCodeAndDamageLevelAndPartyRoleAndEnabledTrueOrderByIdAsc(
            String reasonCode, DamageLevel damageLevel, RuleParty partyRole);

    Optional<RuleCatalog> findByRuleCode(String ruleCode);

    List<RuleCatalog> findAllByOrderByReasonCodeAscDamageLevelAscPartyRoleAsc();

    /** 判责前先问一句「这个争议类型 + 损害程度到底有没有规则」，没有就不能让用户白等 */
    boolean existsByReasonCodeAndDamageLevelAndEnabledTrue(String reasonCode, DamageLevel damageLevel);

    /**
     * 新维度查表：一次把该事由下的启用规则全部取回，在内存里按 8 级回退挑选。
     *
     * <p>为什么不在数据库里写 8 个派生查询：规则表总共 17 行，一个事由最多 3 行，
     * 内存里挑比维护八条长得几乎一样的 finder 稳得多——回退顺序是业务语义，
     * 它应该只在一处被写下来。
     */
    List<RuleCatalog> findAllByReasonCodeAndEnabledTrueOrderByIdAsc(String reasonCode);

    /** 种子补齐前查四元组是否已被占用，避免撞 uk_rule_scope_key 把启动搞崩 */
    boolean existsByReasonCodeAndSubReasonCodeAndImpactScopeAndPartyRole(
            String reasonCode, String subReasonCode, String impactScope, RuleParty partyRole);
}
