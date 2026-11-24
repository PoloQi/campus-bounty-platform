package com.campus.bounty.dispute;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RuleCatalogHistoryRepository extends JpaRepository<RuleCatalogHistory, Long> {
    /** 管理端按规则看变更史，最新的在前 */
    List<RuleCatalogHistory> findByRuleCodeOrderByIdDesc(String ruleCode);
}
