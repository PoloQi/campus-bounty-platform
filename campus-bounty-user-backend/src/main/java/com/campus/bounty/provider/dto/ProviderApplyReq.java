package com.campus.bounty.provider.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 申请成为校内服务者。店铺名必填——「同学的服务铺」这种默认值不该由用户负担 */
@Data
public class ProviderApplyReq {
    @NotBlank(message = "店铺名不能为空")
    @Size(max = 40, message = "店铺名最多 40 字")
    private String shopName;

    @Size(max = 200, message = "店铺简介最多 200 字")
    private String shopIntro;

    @Size(max = 300, message = "申请说明最多 300 字")
    private String applyReason;
}
