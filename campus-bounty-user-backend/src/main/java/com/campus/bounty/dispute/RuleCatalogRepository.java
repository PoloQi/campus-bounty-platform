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

    /** 种子补齐前查三元组是否已被占用，避免撞 uk_rule_key 把启动搞崩 */
    boolean existsByReasonCodeAndDamageLevelAndPartyRole(String reasonCode, DamageLevel damageLevel, RuleParty partyRole);
}
