package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.EvidenceType;

/**
 * 提交举证。roundNo 缺省为 1（首发），2 表示补充举证。
 *
 * <p>留了 3 参构造器是因为「不写轮次」的语义天然唯一：不说明就是首发。
 * 这和损害程度不同——后者没有天然默认值，编一个就是编事实。
 */
public record EvidenceReq(EvidenceType type, Integer roundNo, String content, String url) {

    public EvidenceReq(EvidenceType type, String content, String url) {
        this(type, null, content, url);
    }
}
