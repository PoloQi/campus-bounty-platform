package com.campus.bounty.provider.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 审核动作附带的意见。驳回时必填（理由要让人能整改），通过/暂停时可留空并落默认文案 */
@Data
public class ProviderReviewReq {
    @Size(max = 200, message = "审核意见最多 200 字")
    private String comment;
}
