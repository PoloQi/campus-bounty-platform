package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.PartyRole;

public record VoteReq(PartyRole vote, String reason) {
}
