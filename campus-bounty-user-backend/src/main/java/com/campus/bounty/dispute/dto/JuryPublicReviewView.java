package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.PartyRole;
import lombok.Data;

import java.time.LocalDateTime;

/** 评审员序号仅在当前案件内有意义，不能用于跨案追踪用户。 */
@Data
public class JuryPublicReviewView {
    private String reviewerLabel;
    private PartyRole vote;
    private String reason;
    private LocalDateTime votedAt;
}
