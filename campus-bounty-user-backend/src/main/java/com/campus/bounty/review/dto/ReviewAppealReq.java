package com.campus.bounty.review.dto;

import lombok.Data;

@Data
public class ReviewAppealReq {
    /** FALSE 虚假 / MALICIOUS 恶意 / IRRELEVANT 无关 / ABUSIVE 不当 */
    private String type;
    private String reason;
    private String evidence;
}
