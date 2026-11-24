package com.campus.bounty.dispute;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RuleCatalogRepository extends JpaRepository<RuleCatalog, Long> {
    Optional<RuleCatalog> findFirstByReasonCodeAndDamageLevelAndPartyRoleAndEnabledTrueOrderByIdAsc(
            ReasonCode reasonCode, DamageLevel damageLevel, RuleParty partyRole);

    Optional<RuleCatalog> findByRuleCode(String ruleCode);

    List<RuleCatalog> findAllByOrderByReasonCodeAscDamageLevelAscPartyRoleAsc();
}
