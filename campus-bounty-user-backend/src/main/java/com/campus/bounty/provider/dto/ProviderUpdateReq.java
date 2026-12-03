package com.campus.bounty.provider.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 修改店铺资料。只有 APPROVED 服务者能改——审核中改店名，会让审核员看的那份材料和最终挂牌的不一致 */
@Data
public class ProviderUpdateReq {
    @NotBlank(message = "店铺名不能为空")
    @Size(max = 40, message = "店铺名最多 40 字")
    private String shopName;

    @Size(max = 200, message = "店铺简介最多 200 字")
    private String shopIntro;
}
