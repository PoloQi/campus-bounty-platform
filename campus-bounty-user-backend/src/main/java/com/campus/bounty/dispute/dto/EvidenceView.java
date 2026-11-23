package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.EvidenceType;
import com.campus.bounty.dispute.PartyRole;
import lombok.Data;

import java.time.LocalDateTime;

/** 证据视图。刻意不带上传人 id——陪审员只需要知道"是买方提交的还是卖方提交的" */
@Data
public class EvidenceView {
    private PartyRole party;
    private EvidenceType type;
    private String content;
    private String url;
    private LocalDateTime createdAt;
}
