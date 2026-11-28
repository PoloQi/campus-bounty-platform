package com.campus.bounty.trade.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 定向邀请：发布悬赏的全部字段 + 被邀请人。
 *
 * <p>继承 {@link PublishReq} 是为了复用标题/描述/赏金/分类/地址/截止的校验，
 * 不另建一套容易漂移的约束。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class InviteReq extends PublishReq {
    @NotNull(message = "被邀请人不能为空")
    @Positive(message = "被邀请人无效")
    private Long inviteeId;
}