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

    /**
     * 店铺封面。{@code null} 表示不改动（老客户端不认这个字段），
     * 空串表示恢复默认封面，其余必须是以 {@code /uploads/} 开头的平台相对路径。
     */
    @Size(max = 200, message = "封面地址最多 200 字")
    private String coverUrl;
}
