package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.EvidenceType;

public record EvidenceReq(EvidenceType type, String content, String url) {
}
