package com.campus.bounty.review.dto;

import lombok.Data;

@Data
public class ReviewHandleReq {
    /** UPHELD 成立并隐藏 / FOLD_OR_HIDE 折叠 / REJECTED 驳回 */
    private String result;
    private String comment;
}
