package com.campus.bounty.provider.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 新增档期。
 *
 * <p>只收「开始 / 结束」两个绝对时刻，不收「每周三 9 点」这类周期规则：
 * 周期排班要处理节假日与临时调整，而本迭代明确不做改期——换时间走取消重下。
 */
@Data
public class SlotCreateReq {
    @NotNull(message = "请填写时段开始时间")
    private LocalDateTime startAt;

    @NotNull(message = "请填写时段结束时间")
    private LocalDateTime endAt;
}
