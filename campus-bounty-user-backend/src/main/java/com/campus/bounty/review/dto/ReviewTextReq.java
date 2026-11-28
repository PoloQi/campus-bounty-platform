package com.campus.bounty.review.dto;

import lombok.Data;

/** 追加与回复共用：两者都只是「一段文字 + 各自的窗口规则」，窗口在服务层判 */
@Data
public class ReviewTextReq {
    private String content;
}
