package com.campus.bounty.credit;

import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.PartyRole;

/**
 * 一条有效评审事实。
 *
 * <p>「有效」= 投过票 <b>且</b> 该案件已有终局裁决单。没结案的票不参与等级，
 * 因为此刻根本无法判断他投得对不对，把未定案件算进分母会奖励瞎猜。
 */
public record JuryFactRow(Long jurorId, PartyRole vote, Liability liability) {

    /** 与终局一致：投的方向就是最终认定的责任方 */
    public boolean agreed() {
        if (vote == null || liability == null) {
            return false;
        }
        return switch (liability) {
            case BUYER -> vote == PartyRole.BUYER;
            case SELLER -> vote == PartyRole.SELLER;
            // 双方有责 / 不可抗力 / 无法认定 都不算「投中」，否则随便投一边也能拿一致率
            default -> false;
        };
    }
}
