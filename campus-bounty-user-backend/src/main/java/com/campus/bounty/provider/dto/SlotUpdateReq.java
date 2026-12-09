package com.campus.bounty.provider.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 调整已有档期的时间。
 *
 * <p>与新增共用「开始 / 结束」两个绝对时刻，但不复用 {@link SlotCreateReq}：
 * 两者将来会被不同地放宽（新增可能支持批量排一周，改期要额外处理已成交的协商），
 * 合成一个类以后一定会出现「新增才需要的字段，改期时是空」的分支。
 *
 * <p>只改时间，不改状态：关闭走 DELETE，重新开放走单独的入口，
 * 让「这条档期现在能不能卖」永远只有一个字段说了算。
 */
@Data
public class SlotUpdateReq {
    @NotNull(message = "请填写时段开始时间")
    private LocalDateTime startAt;

    @NotNull(message = "请填写时段结束时间")
    private LocalDateTime endAt;
}
