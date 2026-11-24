package com.campus.bounty.dispute;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CaseEvidenceRepository extends JpaRepository<CaseEvidence, Long> {
    List<CaseEvidence> findByCaseIdOrderByIdAsc(Long caseId);

    long countByCaseId(Long caseId);

    long countByCaseIdAndParty(Long caseId, com.campus.bounty.dispute.PartyRole party);

    long countByCaseIdAndPartyAndRoundNo(Long caseId, com.campus.bounty.dispute.PartyRole party, int roundNo);
}
