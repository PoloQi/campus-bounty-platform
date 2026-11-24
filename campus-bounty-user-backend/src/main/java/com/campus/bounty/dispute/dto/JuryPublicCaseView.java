package com.campus.bounty.dispute.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 三天公示的字段白名单。 */
@Data
public class JuryPublicCaseView {
    private Long caseId;
    private String reasonCode;
    private String reason;
    private BigDecimal amount;
    private String buyerLabel;
    private String sellerLabel;
    private String verdictSummary;
    private String voteSummary;
    private LocalDateTime publicUntil;
    private List<EvidenceView> evidences;
    private List<JuryPublicReviewView> reviews;
}
